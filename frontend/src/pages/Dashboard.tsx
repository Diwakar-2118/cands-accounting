import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { send } from '../api';
import { canRun, useEnv, useMe } from '../App';
import { Bars, Card, ErrorBox, Kpi, KpiValue, Status, useApi } from '../components';
import { fmtDateTime, fmtTime, groupDigits, humanize, istDate } from '../format';
import { Dependency, ExecutionSummary, moduleLabel } from '../types';
import SchemeProcessorSection from './SchemeProcessorView';
import ProcessorPies from './ProcessorPies';
import CandsDetails, { listUrl, RANGES, useCandsSummary } from './CandsLive';
import CandsOverview from './CandsOverview';
import ReconOverview from './ReconOverview';

type Overview = {
  configLabel?: string;
  source: { configured: boolean; reachable: boolean; database?: string; problem?: string; latencyMs?: number };
  dependencies: Dependency[];
  execution: ExecutionSummary | null;
  message?: string;
  kpis?: Record<string, KpiValue>;
  headline?: Record<string, KpiValue>;
  byProcessor?: Record<string, { count: number; failed: number }>;
  byPaymentMethod?: Record<string, { count: number; failed: number }>;
  exceptionsBySeverity?: Record<string, number>;
  exceptionsByModule?: Record<string, number>;
};

/** Headline cards: [key, label, tone, hint]. Rates are computed on the server from real counts only. */
const HEADLINE: [string, string, 'good' | 'bad' | 'warn' | 'acc' | 'plain', string][] = [
  ['approvalRate', 'Approval rate', 'good', 'approved ÷ classified transactions'],
  ['approved', 'Approved', 'good', 'status classified as success'],
  ['declined', 'Failed', 'bad', 'status classified as failed'],
  ['inFlight', 'Pending', 'warn', 'status classified as pending'],
  ['reconMatchRate', 'Recon match rate', 'plain', 'matched ÷ (matched + missing either side)'],
  ['accountingCoverage', 'Accounting coverage', 'acc', 'posted ÷ (posted + pending + failed)'],
  ['reportCompletion', 'Reports delivered', 'plain', 'generated ÷ expected'],
  ['modulesPassing', 'Modules passing', 'plain', 'modules finished with status SUCCESS'],
  ['exceptionsTotal', 'Exceptions', 'warn', 'raised in this execution'],
  ['exceptionsCritical', 'Critical + high', 'bad', 'exceptions needing attention first'],
  ['exceptionsOpen', 'Open exceptions', 'warn', 'not yet acknowledged or resolved'],
];

const KPI_GROUPS: { title: string; items: [string, string, boolean?][] }[] = [
  { title: 'Transactions', items: [['totalTransactions', 'Total transactions'], ['totalAmountByCurrency', 'Total amount'], ['duplicateTransactions', 'Duplicate transactions', true]] },
  { title: 'Reports & files', items: [['expectedReports', 'Expected reports'], ['reportsGenerated', 'Reports generated'], ['missingReports', 'Missing reports', true], ['incomingFiles', 'Incoming files'], ['outgoingFiles', 'Outgoing files'], ['filesProcessed', 'Files processed'], ['filesFailed', 'Files failed', true], ['outgoingRecordsMissing', 'Txns missing from outgoing file', true]] },
  { title: 'Reconciliation, accounting & settlement', items: [['matchedTransactions', 'Matched'], ['unmatchedTransactions', 'Unmatched', true], ['accountingCompleted', 'Accounting completed'], ['accountingPending', 'Accounting pending', true], ['accountingFailed', 'Accounting failed', true], ['settlementCompleted', 'Settlement completed'], ['settlementPending', 'Settlement pending', true]] },
  { title: 'C&S utilities', items: [['jvNotTriggered', 'JV not triggered', true], ['jvNotCompleted', 'JV not completed', true], ['bdfNotGenerated', 'BDF not generated', true]] },
];


export default function Dashboard() {
  const me = useMe();
  const env = useEnv();
  const { data, error, reload } = useApi<Overview>('/api/dashboard/overview');
  const live = !!env.list?.liveSync.enabled;
  // Live sync re-runs the validation on the server; the dashboard follows it.
  useEffect(() => {
    const t = setInterval(reload, live ? 20000 : 60000);
    return () => clearInterval(t);
  }, [live]);
  const [running, setRunning] = useState<string | null>(null);
  const [runError, setRunError] = useState<string | null>(null);

  const start = async () => {
    setRunError(null);
    try {
      const e = await send<{ id: string }>('POST', '/api/executions', { businessDate: istDate(0), trigger: 'MANUAL' });
      setRunning(e.id);
      const poll = setInterval(async () => {
        try {
          const r = await fetchStatus(e.id);
          if (r !== 'RUNNING') {
            clearInterval(poll);
            setRunning(null);
            reload();
          }
        } catch {
          clearInterval(poll);
          setRunning(null);
        }
      }, 2000);
    } catch (err) {
      setRunError((err as Error).message);
    }
  };

  const [tab, setTab] = useState<'overview' | 'validation'>('overview');
  const today = istDate(0);
  const [from, setFrom] = useState(today);
  const [to, setTo] = useState(today);
  const cands = useCandsSummary(from, to);
  const liveRange = cands.data?.live ?? to >= today;

  const ex = data?.execution;
  return (
    <>
      <div className="recon-top">
        <div>
          <h1 className="recon-h1-plain">
            {env.list?.activeName && <span className="env-chip">{env.list.activeName}</span>}
            {liveRange && tab === 'overview' && <span className="live-pill live"><i />Live</span>}
          </h1>
          <div className="muted recon-subtitle">
            C&amp;S → Accounting · {cands.loading ? 'fetching from the C&S application…'
              : cands.data?.state === 'ERROR' ? 'the C&S application is not answering – retrying every 30 s'
              : cands.data?.finishedAt ? `all statuses · fetched ${fmtTime(cands.data.finishedAt)}${liveRange ? ' · updates every 30 s' : ''}`
                : 'live from the C&S application and the accounting database (read-only)'}
          </div>
        </div>
        {tab === 'overview' ? (
          <span className="filters" style={{ margin: 0, alignItems: 'flex-end' }}>
            <span className="seg-toggle" role="group" aria-label="Range">
              {RANGES.map((x) => {
                const [f, t] = x.range();
                return <button key={x.label} className={f === from && t === to ? 'on' : ''} onClick={() => { setFrom(f); setTo(t); }}>{x.label}</button>;
              })}
            </span>
            <label>From<input type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} /></label>
            <label>To<input type="date" value={to} min={from} max={today} onChange={(e) => setTo(e.target.value)} /></label>
            <button className="primary" onClick={cands.refresh} disabled={cands.loading}>{cands.loading ? 'Fetching…' : '↻ Refresh'}</button>
          </span>
        ) : canRun(me) && (
          <span className="filters" style={{ margin: 0 }}>
            <button className="primary" onClick={start} disabled={!!running}>
              {running ? 'Running…' : 'Run validation (today)'}
            </button>
          </span>
        )}
      </div>
      <nav className="recon-tabs">
        <button className={tab === 'overview' ? 'on' : ''} onClick={() => setTab('overview')}>Overview</button>
        <Link to={listUrl(from, to, {})}>Transactions</Link>
        <Link to={listUrl(from, to, { accounting: 'NOT_IN' })}>Discrepancies</Link>
        <Link to="/accounting-ledger">Accounting ledger</Link>
        <Link to="/exceptions">Exceptions</Link>
        <button className={tab === 'validation' ? 'on' : ''} onClick={() => setTab('validation')}>Validation run</button>
      </nav>

      {tab === 'overview' && (
        <>
          <ErrorBox error={cands.error || (cands.data?.state === 'ERROR' ? cands.data.error ?? 'Fetch failed' : null)} />
          {cands.loading && !cands.data?.result && <div className="loading-bar"><i /></div>}
          <div style={{ opacity: cands.loading ? 0.55 : 1, transition: 'opacity .2s' }}>
            {cands.data?.state === 'ERROR' && !cands.data.result && (
              <div className="card muted">
                The overview fills in as soon as the C&amp;S application answers again. Accounting entries can still be checked in the{' '}
                <Link to={`/accounting-ledger?from=${from}&to=${to}`}>Accounting ledger</Link>.
              </div>
            )}
            <ReconOverview data={cands.data} />
            <ProcessorPies data={cands.data} />
            <CandsOverview data={cands.data} />
            <CandsDetails data={cands.data} />
          </div>
        </>
      )}

      {tab === 'validation' && <>
      {data?.configLabel && <div className="banner">Configuration: {data.configLabel}</div>}
      <ErrorBox error={error || runError} />
      {data && !ex && <div className="card">{data.message}</div>}
      {ex && (
        <Card
          title={<>Execution {ex.id}</>}
          sub={`business date ${ex.businessDate} · ${humanize(ex.trigger)} by ${ex.triggeredBy} · ${fmtDateTime(ex.startedAt)}`}
          actions={<Status value={ex.status} />}
        >
          <div className="grid kpis">
            <Kpi label="Records fetched" kpi={{ value: ex.totalFetched }} />
            <Kpi label="Processed" kpi={{ value: ex.totalProcessed }} />
            <Kpi label="Skipped (with reason)" kpi={{ value: ex.totalSkipped }} />
            <Kpi label="Passed" kpi={{ value: ex.totalPassed }} />
            <Kpi label="Failed" kpi={{ value: ex.totalFailed }} alertWhenPositive />
            <div className="kpi">
              <div className="label">Fetched = processed + skipped</div>
              <div className="value" style={{ fontSize: 16 }}><Status value={ex.completenessHolds ? 'PASS' : 'FAIL'} /></div>
            </div>
          </div>
        </Card>
      )}
      {ex && data?.headline && (
        <div className="headline">
          {HEADLINE.map(([k, label, tone, hint]) => {
            const v = data.headline?.[k]?.value;
            const shown = v === null || v === undefined ? '—' : typeof v === 'number' ? groupDigits(v) : String(v);
            return (
              <div key={k} className={`hl ${tone}`} title={data.headline?.[k]?.reason ?? hint}>
                <div className="hl-label">{label}</div>
                <div className="hl-value">{shown}</div>
                <div className="hl-hint">{v === null || v === undefined ? data.headline?.[k]?.reason ?? 'module not run' : hint}</div>
              </div>
            );
          })}
        </div>
      )}
      {ex && <SchemeProcessorSection executionId={ex.id} />}
      {ex &&
        KPI_GROUPS.map((g) => (
          <Card key={g.title} title={g.title}>
            <div className="grid kpis">
              {g.items.map(([k, label, alert]) => (
                <Kpi key={k} label={label} kpi={data?.kpis?.[k]} alertWhenPositive={alert} />
              ))}
            </div>
          </Card>
        ))}
      {ex && (
        <Card title="Module status" sub="incomplete modules are never counted as success">
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Module</th><th>Status</th><th className="num">Fetched</th><th className="num">Processed</th>
                  <th className="num">Skipped</th><th className="num">Passed</th><th className="num">Failed</th>
                  <th className="num">Exceptions</th><th>Blocking issues</th>
                </tr>
              </thead>
              <tbody>
                {ex.modules.map((m) => (
                  <tr key={m.module}>
                    <td><Link to={`/module/${m.module}?executionId=${ex.id}`}>{moduleLabel(m.module)}</Link></td>
                    <td><Status value={m.status} /></td>
                    <td className="num">{groupDigits(m.fetched)}</td>
                    <td className="num">{groupDigits(m.processed)}</td>
                    <td className="num">{groupDigits(m.skipped)}</td>
                    <td className="num">{groupDigits(m.passed)}</td>
                    <td className="num">{groupDigits(m.failed)}</td>
                    <td className="num">
                      {m.exceptions > 0 ? <Link to={`/exceptions?executionId=${ex.id}&module=${m.module}`}>{groupDigits(m.exceptions)}</Link> : 0}
                    </td>
                    <td className="muted" style={{ fontSize: 12 }}>{m.blockingIssues.join(' · ')}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Card>
      )}
      {ex && (
        <div className="grid two">
          <Card title="Exceptions by module"><Bars data={relabel(data?.exceptionsByModule)} unit="exceptions" /></Card>
          <Card title="Exceptions by severity"><Bars data={data?.exceptionsBySeverity} unit="exceptions" /></Card>
        </div>
      )}
      {data && (
        <div className="grid two">
          <Card title="Data source" actions={<Status value={data.source.reachable ? 'SATISFIED' : 'MISSING'} />}>
            <p>
              Database <b>{data.source.database ?? '—'}</b> · {data.source.reachable ? `reachable (${data.source.latencyMs} ms)` : data.source.problem}
            </p>
            <p className="muted">Read-only access. The platform never writes to the C&amp;S, accounting or settlement data.</p>
          </Card>
          <Card title="Dependency register" sub="inputs still needed">
            <table>
              <tbody>
                {data.dependencies.map((d) => (
                  <tr key={d.id}>
                    <td className="mono">{d.id}</td>
                    <td>{d.name}<div className="muted" style={{ fontSize: 12 }}>{d.detail}</div></td>
                    <td><Status value={d.state} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </div>
      )}
      </>}
    </>
  );
}

function relabel(m?: Record<string, number>) {
  return m ? Object.fromEntries(Object.entries(m).map(([k, v]) => [moduleLabel(k) || humanize(k), v])) : m;
}

async function fetchStatus(id: string): Promise<string> {
  const { get } = await import('../api');
  return (await get<{ status: string }>(`/api/executions/${id}`)).status;
}

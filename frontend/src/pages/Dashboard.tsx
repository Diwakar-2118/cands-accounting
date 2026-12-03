import { useState } from 'react';
import { Link } from 'react-router-dom';
import { send } from '../api';
import { canRun, useMe } from '../App';
import { Bars, Card, ErrorBox, Kpi, KpiValue, Status, useApi } from '../components';
import { fmtDateTime, groupDigits, humanize } from '../format';
import { Dependency, ExecutionSummary, moduleLabel } from '../types';

type Overview = {
  configLabel?: string;
  source: { configured: boolean; reachable: boolean; database?: string; problem?: string; latencyMs?: number };
  dependencies: Dependency[];
  execution: ExecutionSummary | null;
  message?: string;
  kpis?: Record<string, KpiValue>;
  byProcessor?: Record<string, { count: number; failed: number }>;
  byPaymentMethod?: Record<string, { count: number; failed: number }>;
  exceptionsBySeverity?: Record<string, number>;
  exceptionsByModule?: Record<string, number>;
};

const KPI_GROUPS: { title: string; items: [string, string, boolean?][] }[] = [
  { title: 'Transactions', items: [['totalTransactions', 'Total transactions'], ['totalAmountByCurrency', 'Total amount'], ['duplicateTransactions', 'Duplicate transactions', true]] },
  { title: 'Reports & files', items: [['expectedReports', 'Expected reports'], ['reportsGenerated', 'Reports generated'], ['missingReports', 'Missing reports', true], ['incomingFiles', 'Incoming files'], ['outgoingFiles', 'Outgoing files'], ['filesProcessed', 'Files processed'], ['filesFailed', 'Files failed', true], ['outgoingRecordsMissing', 'Txns missing from outgoing file', true]] },
  { title: 'Reconciliation, accounting & settlement', items: [['matchedTransactions', 'Matched'], ['unmatchedTransactions', 'Unmatched', true], ['accountingCompleted', 'Accounting completed'], ['accountingPending', 'Accounting pending', true], ['accountingFailed', 'Accounting failed', true], ['settlementCompleted', 'Settlement completed'], ['settlementPending', 'Settlement pending', true]] },
  { title: 'C&S utilities', items: [['jvNotTriggered', 'JV not triggered', true], ['jvNotCompleted', 'JV not completed', true], ['bdfNotGenerated', 'BDF not generated', true]] },
];

function counts(m?: Record<string, { count: number }>) {
  if (!m) return null;
  return Object.fromEntries(Object.entries(m).map(([k, v]) => [k, v.count]));
}

export default function Dashboard() {
  const me = useMe();
  const { data, error, reload } = useApi<Overview>('/api/dashboard/overview');
  const [bd, setBd] = useState(() => new Date(Date.now() - 86_400_000).toISOString().slice(0, 10));
  const [running, setRunning] = useState<string | null>(null);
  const [runError, setRunError] = useState<string | null>(null);

  const start = async () => {
    setRunError(null);
    try {
      const e = await send<{ id: string }>('POST', '/api/executions', { businessDate: bd, trigger: 'MANUAL' });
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

  const ex = data?.execution;
  return (
    <>
      <div className="topbar">
        <h1>Validation Dashboard</h1>
        {canRun(me) && (
          <span className="filters" style={{ margin: 0 }}>
            <label>
              Business date
              <input type="date" value={bd} onChange={(e) => setBd(e.target.value)} />
            </label>
            <button className="primary" onClick={start} disabled={!!running}>
              {running ? 'Running…' : 'Run validation'}
            </button>
          </span>
        )}
      </div>
      {data?.configLabel && <div className="banner">Configuration: {data.configLabel}</div>}
      <ErrorBox error={error || runError} />
      {data && !ex && <div className="card">{data.message}</div>}
      {ex && (
        <Card
          title={<>Execution {ex.id}</>}
          sub={`business date ${ex.businessDate} · ${ex.trigger} by ${ex.triggeredBy} · ${fmtDateTime(ex.startedAt)}`}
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
          <Card title="Transactions by processor" sub="count"><Bars data={counts(data?.byProcessor)} unit="transactions" /></Card>
          <Card title="Transactions by payment method" sub="count"><Bars data={counts(data?.byPaymentMethod)} unit="transactions" /></Card>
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

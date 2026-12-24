import { FormEvent, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { get, qs, send } from '../api';
import { canRun, useMe } from '../App';
import { ErrorBox, Status, useApi } from '../components';
import { fmtDateTime, fmtTime, groupDigits, humanize, istDate } from '../format';
import { ExceptionRow, ExecutionSummary, MODULES, moduleLabel } from '../types';
import { listUrl, RANGES, Row, useCandsSummary } from './CandsLive';

type Scenario = { id: string; ruleId: string; type: string; given: string; expectedResult: string };
type ScenarioResult = { baselineScenarios: Scenario[]; ai?: { generatedBy: string; ok: boolean; scenarios?: unknown[]; error?: string; model?: string } };
type Finding = { type: string; area: string; finding: string; suggestion: string };
type TxnRow = Record<string, string> & { accountingEntries?: unknown };
type TxnPage = { total: number; rows: TxnRow[] };

/** Quality bands for a pass rate – stated on the page so nobody has to guess what "Good" means. */
const GOOD = 95;
const AVERAGE = 70;
const band = (rate: number | null) => (rate == null ? 'none' : rate >= GOOD ? 'good' : rate >= AVERAGE ? 'average' : 'poor');
const BAND_LABEL: Record<string, string> = { good: 'Good', average: 'Average', poor: 'Poor', none: 'No data' };
const rateOf = (pass: number, fail: number) => (pass + fail === 0 ? null : (pass * 100) / (pass + fail));
const fmtRate = (v: number | null) => (v == null ? '—' : `${Math.round(v)}%`);

type Tab = 'overview' | 'scenarios' | 'edge' | 'bugs';

/**
 * Test case & bug generation. Test cases are deterministic: every C&S transaction must have an accounting entry
 * (matched on RRN), every data check must pass, every validation rule result counts. AI suggestions stay labelled
 * and advisory; nothing here changes a validation result or a business record.
 */
export default function QaAssist() {
  const [tab, setTab] = useState<Tab>('overview');
  const today = istDate(0);
  const [from, setFrom] = useState(today);
  const [to, setTo] = useState(today);
  const cands = useCandsSummary(from, to);
  const overview = useApi<{ execution: ExecutionSummary | null }>('/api/dashboard/overview');
  const ex = overview.data?.execution ?? null;

  return (
    <>
      <div className="ts-hero">
        <div>
          <h1>Test Case &amp; Bug Generation</h1>
          <div>Requirements → test scenarios, missing edge cases and structured bug reports, from live C&amp;S and accounting data</div>
        </div>
        <span className="filters" style={{ margin: 0, alignItems: 'flex-end' }}>
          <span className="seg-toggle" role="group" aria-label="Range">
            {RANGES.map((x) => {
              const [f, t] = x.range();
              return <button key={x.label} className={f === from && t === to ? 'on' : ''} onClick={() => { setFrom(f); setTo(t); }}>{x.label}</button>;
            })}
          </span>
          <label>From<input type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} /></label>
          <label>To<input type="date" value={to} min={from} max={today} onChange={(e) => setTo(e.target.value)} /></label>
        </span>
      </div>
      <nav className="ts-tabs">
        {([['overview', 'Overview'], ['scenarios', 'Requirement → scenarios'], ['edge', 'Missing edge cases'], ['bugs', 'Bug reports']] as [Tab, string][]).map(([k, l]) => (
          <button key={k} className={tab === k ? 'on' : ''} onClick={() => setTab(k)}>{l}</button>
        ))}
      </nav>
      <ErrorBox error={cands.error || (cands.data?.state === 'ERROR' ? cands.data.error ?? 'C&S fetch failed' : null) || overview.error} />
      {tab === 'overview' && <Overview summary={cands.data} ex={ex} loading={cands.loading} openBugs={() => setTab('bugs')} />}
      {tab === 'scenarios' && <Scenarios />}
      {tab === 'edge' && <EdgeCases />}
      {tab === 'bugs' && <BugReports from={from} to={to} ex={ex} />}
    </>
  );
}

// ------------------------------------------------------------------------------------------------ overview

function Overview({ summary, ex, loading, openBugs }: {
  summary: ReturnType<typeof useCandsSummary>['data']; ex: ExecutionSummary | null; loading: boolean; openBugs: () => void;
}) {
  const r = summary?.result;
  const acc = r?.accounting;
  const accReady = acc?.state === 'READY';
  const [donutPlatform, setDonutPlatform] = useState<string>('ALL');
  const [cardFilter, setCardFilter] = useState<string>('all');

  // Accounting test cases: one per C&S transaction.
  const accPass = accReady ? acc?.in ?? 0 : 0;
  const accFail = accReady ? acc?.notIn ?? 0 : 0;
  const accOther = accReady ? acc?.checking ?? 0 : r?.totals.total ?? 0;
  // Data checks on the fetch itself.
  const checksPass = r?.checks.filter((c) => c.passed).length ?? 0;
  const checksFail = (r?.checks.length ?? 0) - checksPass;
  // Validation run (records validated by the rule modules).
  const runPass = ex?.totalPassed ?? 0;
  const runFail = ex?.totalFailed ?? 0;
  const runOther = ex ? ex.totalSkipped : 0;

  const totalCases = accPass + accFail + accOther + (r?.checks.length ?? 0) + runPass + runFail + runOther;
  const overallRate = rateOf(accPass + checksPass + runPass, accFail + checksFail + runFail);

  const platforms: Row[] = r?.byPlatform ?? [];
  const pick = donutPlatform === 'ALL' ? null : platforms.find((p) => p.key === donutPlatform);
  const dPass = pick ? pick.inAccounting ?? 0 : accPass;
  const dFail = pick ? pick.notInAccounting ?? 0 : accFail;
  const dOther = pick ? pick.total - (pick.inAccounting ?? 0) - (pick.notInAccounting ?? 0) : accOther;

  const cards = platforms.map((p) => {
    const pass = p.inAccounting ?? 0;
    const fail = p.notInAccounting ?? 0;
    const rate = accReady ? rateOf(pass, fail) : null;
    return { p, pass, fail, other: p.total - pass - fail, rate, band: band(rate) };
  });
  const counts = { good: 0, average: 0, poor: 0, none: 0 } as Record<string, number>;
  cards.forEach((c) => counts[c.band]++);
  const shown = cardFilter === 'all' ? cards : cards.filter((c) => c.band === cardFilter);

  return (
    <div style={{ opacity: loading ? 0.55 : 1, transition: 'opacity .2s' }}>
      <div className="ts-kpis">
        <div className="ts-kpi">
          <div className="ts-kpi-head"><span>Total test cases executed</span><span className="ts-ico">◈</span></div>
          <div className="ts-kpi-value">{groupDigits(totalCases)}</div>
          <div className="muted">{groupDigits(accPass + accFail + accOther)} accounting · {r?.checks.length ?? 0} data checks · {groupDigits(runPass + runFail + runOther)} validation run</div>
        </div>
        <div className="ts-kpi">
          <div className="ts-kpi-head"><span>Defects found</span><span className="ts-ico">⚑</span></div>
          <div className="ts-kpi-value txt-bad">{groupDigits(accFail + checksFail + runFail)}</div>
          <div className="muted">
            {groupDigits(accFail)} not in accounting · {checksFail} data checks · {groupDigits(runFail)} rule failures{' '}
            <button className="link" onClick={openBugs}>bug reports ›</button>
          </div>
        </div>
        <div className="ts-kpi">
          <div className="ts-kpi-head"><span>Overall pass rate</span><span className="ts-ico">✓</span></div>
          <div className={`ts-kpi-value ${band(overallRate) === 'good' ? 'txt-good' : band(overallRate) === 'poor' ? 'txt-bad' : 'txt-warn'}`}>{fmtRate(overallRate)}</div>
          <div className="ts-bar"><i className={band(overallRate)} style={{ width: `${overallRate ?? 0}%` }} /></div>
        </div>
      </div>

      <div className="ts-row three">
        <div className="rcard">
          <h3>Accounting test cases <small className="muted">C&amp;S transaction has an accounting entry</small></h3>
          <div className="ts-subtabs">
            {['ALL', ...platforms.map((p) => p.key)].map((k) => (
              <button key={k} className={donutPlatform === k ? 'on' : ''} onClick={() => setDonutPlatform(k)}>{k === 'ALL' ? 'All' : k}</button>
            ))}
          </div>
          {!accReady && <p className="muted" style={{ fontSize: 12 }}>{acc?.message ?? 'Accounting not checked yet – counted as Other.'}</p>}
          <PassFailDonut pass={dPass} fail={dFail} other={dOther} />
        </div>
        <div className="rcard">
          <h3>Validation run <small className="muted">{ex ? `${ex.id} · ${ex.businessDate}` : 'no run yet'}</small></h3>
          {ex ? (
            <>
              <PassFailDonut pass={runPass} fail={runFail} other={runOther} otherLabel="Skipped" />
              <p className="muted" style={{ fontSize: 12, margin: '6px 0 0' }}>
                {ex.modules.filter((m) => m.status === 'SUCCESS').length} of {ex.modules.length} modules finished · <Status value={ex.status} />
              </p>
            </>
          ) : <p className="muted">Run a validation from the Dashboard → Validation run tab.</p>}
        </div>
        <div className="rcard">
          <h3>Test quality score <small className="muted">pass rate per platform</small></h3>
          <QualityBlock title="Platforms" items={cards.map((c) => c.band)} />
          {ex && <QualityBlock title="Validation modules" items={ex.modules.map((m) => band(rateOf(m.passed, m.failed)))} />}
          <QualityBlock title="Data checks" items={r?.checks.map((c) => (c.passed ? 'good' : 'poor')) ?? []} />
          <p className="muted" style={{ fontSize: 11, margin: '8px 0 0' }}>Good ≥ {GOOD}% · Average ≥ {AVERAGE}% · Poor below {AVERAGE}% (pass ÷ (pass + fail)).</p>
        </div>
      </div>

      <div className="ts-filter-tabs">
        <span className="ts-section">Platform test suites</span>
        {(['all', 'good', 'average', 'poor'] as const).map((k) => (
          <button key={k} className={cardFilter === k ? 'on' : ''} onClick={() => setCardFilter(k)}>
            {k === 'all' ? `All (${cards.length})` : `${BAND_LABEL[k]} (${counts[k]})`}
          </button>
        ))}
      </div>
      {shown.length === 0 && <p className="muted">{r ? 'No platform in this band.' : summary?.state === 'ERROR' ? 'C&S transactions are not available – see the message above.' : summary?.message ?? 'Loading C&S transactions…'}</p>}
      <div className="ts-cards">
        {shown.map(({ p, pass, fail, other, rate, band: b }) => (
          <div key={p.key} className="ts-card">
            <div className="ts-card-head"><b>{p.key}</b><span className={`ts-band ${b}`}>{BAND_LABEL[b]}</span></div>
            <div className="ts-card-rate"><span>Pass rate</span><span>{fmtRate(rate)}</span></div>
            <div className="ts-bar"><i className={b} style={{ width: `${rate ?? 0}%` }} /></div>
            <div className="ts-card-nums">
              <div><span>Test cases</span><b className="txt-acc2">{groupDigits(p.total)}</b></div>
              <div><span>Pass</span><b className="txt-good">{groupDigits(pass)}</b></div>
              <div><span>Fail</span><b className="txt-bad">{groupDigits(fail)}</b></div>
              <div><span>Other</span><b className="txt-warn">{groupDigits(other)}</b></div>
            </div>
            <div className="ts-card-meta">
              <div><span>Approved / failed txns</span>{groupDigits(p.success)} / {groupDigits(p.failed)}</div>
              <div><span>Last checked</span>{acc?.checkedAt ? fmtTime(acc.checkedAt) : '—'}</div>
            </div>
            <div className="ts-card-actions">
              <Link className="ts-btn" to={listUrl(r!.from, r!.to, { platform: p.key })}>View details</Link>
              {fail > 0 && <Link className="ts-btn bad" to={listUrl(r!.from, r!.to, { platform: p.key, accounting: 'NOT_IN' })}>{fail} failed cases</Link>}
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}

function PassFailDonut({ pass, fail, other, otherLabel = 'Other' }: { pass: number; fail: number; other: number; otherLabel?: string }) {
  const total = pass + fail + other;
  const R = 60;
  const C = 2 * Math.PI * R;
  const parts = [
    { n: pass, color: 'var(--good)' },
    { n: fail, color: 'var(--bad)' },
    { n: other, color: '#b9bec5' },
  ].filter((p) => p.n > 0);
  const GAP = parts.length > 1 ? 2 : 0;
  let off = 0;
  return (
    <div className="ts-donut">
      <svg viewBox="0 0 160 160" role="img" aria-label={`Pass ${pass}, fail ${fail}, ${otherLabel.toLowerCase()} ${other}`}>
        <circle cx={80} cy={80} r={R} fill="none" stroke="var(--muted-bg)" strokeWidth={26} />
        <g transform="rotate(-90 80 80)">
          {parts.map((p, i) => {
            const len = (p.n / Math.max(total, 1)) * C;
            const el = <circle key={i} cx={80} cy={80} r={R} fill="none" stroke={p.color} strokeWidth={26}
              strokeDasharray={`${Math.max(len - GAP, 0.5)} ${C}`} strokeDashoffset={-off} />;
            off += len;
            return el;
          })}
        </g>
        <text x={80} y={78} textAnchor="middle" className="donut-num">{total === 0 ? '—' : fmtRate(rateOf(pass, fail))}</text>
        <text x={80} y={97} textAnchor="middle" className="donut-cap">pass rate</text>
      </svg>
      <div className="ts-donut-legend">
        <div><span>Pass</span><b className="txt-good">{groupDigits(pass)}</b></div>
        <div><span>Fail</span><b className="txt-bad">{groupDigits(fail)}</b></div>
        <div><span>{otherLabel}</span><b className="muted">{groupDigits(other)}</b></div>
      </div>
    </div>
  );
}

function QualityBlock({ title, items }: { title: string; items: string[] }) {
  const c = { good: 0, average: 0, poor: 0 } as Record<string, number>;
  items.forEach((b) => { if (b in c) c[b]++; });
  const n = c.good + c.average + c.poor;
  const worst = c.poor ? 'poor' : c.average ? 'average' : n ? 'good' : 'none';
  return (
    <div className="ts-q">
      <div className="ts-q-head"><span>{title}</span><span className={`ts-band ${worst}`}>{n} {n === 1 ? 'suite' : 'suites'}</span></div>
      <div className="ts-qbar">
        {n === 0 ? <i className="none" style={{ width: '100%' }} /> : (['good', 'average', 'poor'] as const).map((k) => c[k] > 0 && <i key={k} className={k} style={{ width: `${(c[k] / n) * 100}%` }} />)}
      </div>
      <div className="ts-q-legend">
        <span><i className="good" />Good: {c.good}</span><span><i className="average" />Average: {c.average}</span><span><i className="poor" />Poor: {c.poor}</span>
      </div>
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ scenarios / edge cases

function Scenarios() {
  const me = useMe();
  const status = useApi<{ ai: string; model: string; note: string }>('/api/qa-assist/status');
  const [requirement, setRequirement] = useState('');
  const [module, setModule] = useState('');
  const [result, setResult] = useState<ScenarioResult | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const generate = (e: FormEvent) => {
    e.preventDefault();
    setErr(null);
    setBusy(true);
    send<ScenarioResult>('POST', '/api/qa-assist/scenarios', { requirement, module: module || null })
      .then(setResult).catch((x) => setErr(x.message)).finally(() => setBusy(false));
  };
  return (
    <div className="rcard">
      <h3>Requirement → test scenarios <span className="ai-tag">AI is advisory only</span></h3>
      <p className="muted" style={{ marginTop: 0, fontSize: 13 }}>
        Baseline scenarios come from the deterministic rule catalogue. {status.data?.note} AI status: <b>{status.data?.ai ?? '—'}</b>.
      </p>
      <ErrorBox error={err || status.error} />
      {canRun(me) ? (
        <form onSubmit={generate}>
          <div className="filters">
            <label>Module
              <select value={module} onChange={(e) => setModule(e.target.value)}>
                <option value="">All</option>{MODULES.map((m) => <option key={m.key} value={m.key}>{m.label}</option>)}
              </select>
            </label>
          </div>
          <textarea style={{ width: '100%', minHeight: 100 }} value={requirement} onChange={(e) => setRequirement(e.target.value)}
            placeholder="Paste a requirement, e.g. 'Every approved SMART_PAY card transaction must have an Approved Transaction debit in Sundry Suspense Merchant Acquiring'" />
          <button className="primary" type="submit" style={{ marginTop: 8 }} disabled={busy}>{busy ? 'Generating…' : 'Generate scenarios'}</button>
        </form>
      ) : <p className="muted">Generating scenarios needs the QA analyst role.</p>}
      {result && (
        <>
          <h3 style={{ fontSize: 14, marginTop: 16 }}>Baseline scenarios ({result.baselineScenarios.length})</h3>
          <div className="table-scroll" style={{ maxHeight: 460 }}>
            <table>
              <thead><tr><th>ID</th><th>Rule</th><th>Type</th><th>Given</th><th>Expected result</th></tr></thead>
              <tbody>{result.baselineScenarios.map((s) => (
                <tr key={s.id}><td className="mono">{s.id}</td><td className="mono">{s.ruleId}</td><td><span className={`badge ${s.type === 'NEGATIVE' ? 'bad' : s.type === 'POSITIVE' ? 'good' : 'warn'}`}>{s.type}</span></td><td>{s.given}</td><td>{s.expectedResult}</td></tr>
              ))}</tbody>
            </table>
          </div>
          {result.ai && (
            <>
              <h3 style={{ fontSize: 14 }}>AI suggestions <span className="ai-tag">{result.ai.generatedBy}</span></h3>
              {result.ai.ok ? <pre className="box">{JSON.stringify(result.ai.scenarios, null, 2)}</pre> : <p className="muted">Not available: {result.ai.error}</p>}
            </>
          )}
        </>
      )}
    </div>
  );
}

function EdgeCases() {
  const edge = useApi<{ executionId: string; findings: Finding[] }>('/api/qa-assist/edge-cases');
  const findings = edge.data?.findings ?? [];
  const byType = findings.reduce<Record<string, number>>((m, f) => ({ ...m, [f.type]: (m[f.type] ?? 0) + 1 }), {});
  return (
    <div className="rcard">
      <h3>Missing edge cases <small className="muted">latest validation run {edge.data?.executionId ?? '—'}</small></h3>
      <ErrorBox error={edge.error} />
      <div className="chips" style={{ marginBottom: 10 }}>
        {Object.entries(byType).map(([t, n]) => <span key={t} className="chip">{humanize(t)} · {n}</span>)}
      </div>
      {findings.length === 0 ? <p className="muted">No missing edge cases found.</p> : (
        <div className="table-scroll">
          <table>
            <thead><tr><th>Type</th><th>Area</th><th>Finding</th><th>Suggested test</th></tr></thead>
            <tbody>{findings.map((f, i) => (
              <tr key={i}><td><Status value={f.type === 'DEPENDENCY' ? 'MISSING' : 'MEDIUM'} /> {humanize(f.type)}</td><td>{f.area}</td><td>{f.finding}</td><td className="muted">{f.suggestion}</td></tr>
            ))}</tbody>
          </table>
        </div>
      )}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ bug reports

type Bug = {
  key: string;
  source: 'Accounting' | 'Validation rule';
  title: string;
  priority: string;
  severity: string;
  component: string;
  summary: string;
  environment: Record<string, string>;
  steps: string[];
  expected: string;
  actual: string;
  references: Record<string, string>;
  note?: string;
};

/** Structured bug report for a C&S transaction that has no accounting entry – deterministic template, no AI. */
function accountingBug(t: TxnRow, from: string, to: string, env?: string): Bug {
  const failedTxn = t.txnStatus !== 'SUCCESS' && t.txnStatus !== 'VOIDED';
  return {
    key: `ACC-${t.id}`,
    source: 'Accounting',
    title: `[ACCOUNTING][${t.platformType}] C&S transaction ${t.id} (RRN ${t.rrn || '—'}) has no accounting entry`,
    priority: failedTxn ? 'Low' : 'High',
    severity: failedTxn ? 'LOW' : 'HIGH',
    component: `C&S → Accounting · ${t.platformType}`,
    summary: `The ${t.platformType} ${t.schemeCode} transaction ${t.id} with status ${t.txnStatus || 'no status'} for ${t.currency} ${groupDigits(t.amount)} `
      + `was found in the C&S application but no accounting entry in the accounting database carries its RRN.`,
    environment: { environment: env ?? '—', dates: from === to ? from : `${from} → ${to}`, salesTime: (t.salesDateTime || '').replace('T', ' ').slice(0, 19) },
    steps: [
      `Search the C&S application for transaction ${t.id} (sales time ${(t.salesDateTime || '').replace('T', ' ').slice(0, 19)}).`,
      `Note its RRN ${t.rrn || '(missing)'}, status ${t.txnStatus || 'no status'} and amount ${t.currency} ${groupDigits(t.amount)}.`,
      `Search the accounting entries (ae### collections) for ae001 = ${t.rrn || '(RRN)'}.`,
      'Check the Accounting Entry screen for the platform ledger on the same date.',
    ],
    expected: 'At least one accounting entry with ae001 = the transaction RRN.',
    actual: 'No accounting entry found for this RRN.',
    references: {
      transactionId: t.id, rrn: t.rrn || '—', arn: t.arn || '—', platform: t.platformType, scheme: t.schemeCode,
      status: t.txnStatus || 'no status', lifeCycle: t.lifeCycleStatus || '—', merchant: t.merchantName || '—', mid: t.merchantNumber || '—', tid: t.terminalNumber || '—',
    },
    note: failedTxn ? 'Failed / no-status transactions may not be expected to post – confirm the rule before raising.' : undefined,
  };
}

function ruleBug(e: ExceptionRow): Bug {
  return {
    key: `EXC-${e.id}`,
    source: 'Validation rule',
    title: `[${e.module}][${e.ruleId}] ${e.failureReason ?? 'rule failed'}${e.transactionId ? ` – txn ${e.transactionId}` : ''}`,
    priority: ({ CRITICAL: 'Highest', HIGH: 'High', MEDIUM: 'Medium' } as Record<string, string>)[e.severity] ?? 'Low',
    severity: e.severity,
    component: moduleLabel(e.module) || e.module,
    summary: `Validation rule ${e.ruleId} failed${e.transactionId ? ` for transaction ${e.transactionId}` : ''}${e.processor ? ` processed by ${e.processor}` : ''}.`,
    environment: { businessDate: e.businessDate, execution: e.executionId },
    steps: [
      `Open execution ${e.executionId} (business date ${e.businessDate}).`,
      `Locate the source record in collection '${e.collection ?? '—'}'${e.documentId ? `, document id ${e.documentId}` : ''}.`,
      `Check field '${e.field ?? '—'}' against rule ${e.ruleId}.`,
    ],
    expected: e.expectedValue ?? '—',
    actual: e.actualValue ?? '—',
    references: { exceptionId: e.id, transactionId: e.transactionId ?? '—', rrn: e.rrn ?? '—', arn: e.arn ?? '—' },
  };
}

function markdown(b: Bug) {
  const kv = (m: Record<string, string>) => Object.entries(m).map(([k, v]) => `- ${k}: ${v}`).join('\n');
  return `## ${b.title}\n\n**Priority:** ${b.priority} | **Severity:** ${b.severity} | **Component:** ${b.component}\n\n`
    + `### Summary\n${b.summary}\n\n### Environment\n${kv(b.environment)}\n\n### Steps to reproduce\n`
    + b.steps.map((s, i) => `${i + 1}. ${s}`).join('\n')
    + `\n\n### Expected result\n${b.expected}\n\n### Actual result\n${b.actual}\n\n### References\n${kv(b.references)}\n`
    + (b.note ? `\n> ${b.note}\n` : '');
}

function BugReports({ from, to, ex }: { from: string; to: string; ex: ExecutionSummary | null }) {
  const [txns, setTxns] = useState<TxnPage | null>(null);
  const [excs, setExcs] = useState<ExceptionRow[]>([]);
  const [err, setErr] = useState<string | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [copied, setCopied] = useState<string | null>(null);
  const [env, setEnv] = useState<string | undefined>();
  useEffect(() => {
    setErr(null);
    get<TxnPage & { environment?: string }>(`/api/cands-api/transactions${qs({ from, to, accounting: 'NOT_IN', size: 500 })}`)
      .then((p) => { setTxns(p); setEnv(p.environment); }).catch((x) => setErr(x.message));
    if (ex) get<{ items: ExceptionRow[] }>(`/api/exceptions${qs({ executionId: ex.id, status: 'OPEN', size: 200 })}`).then((p) => setExcs(p.items)).catch(() => setExcs([]));
  }, [from, to, ex?.id]);

  const bugs = [...(txns?.rows ?? []).map((t) => accountingBug(t, from, to, env)), ...excs.map(ruleBug)];
  const copy = (b: Bug) => navigator.clipboard?.writeText(markdown(b)).then(() => { setCopied(b.key); setTimeout(() => setCopied(null), 1500); });
  const downloadAll = () => {
    const blob = new Blob([bugs.map(markdown).join('\n---\n\n')], { type: 'text/markdown' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = `bug-reports-${from}${from === to ? '' : `_${to}`}.md`;
    a.click();
    URL.revokeObjectURL(a.href);
  };
  return (
    <div className="rcard">
      <h3>
        Bug reports <small className="muted">{bugs.length} generated · accounting failures {fmtRange(from, to)}{ex ? ` + open rule exceptions of ${ex.id}` : ''}</small>
        {bugs.length > 0 && <button style={{ marginLeft: 'auto' }} onClick={downloadAll}>⬇ Download all (.md)</button>}
      </h3>
      <ErrorBox error={err} />
      {!txns && !err && <div className="loading-bar"><i /></div>}
      {txns && bugs.length === 0 && <p className="muted">No failed test cases – nothing to report.</p>}
      <div className="ts-bugs">
        {bugs.map((b) => (
          <div key={b.key} className={`ts-bug ${open === b.key ? 'open' : ''}`}>
            <button className="ts-bug-head" onClick={() => setOpen(open === b.key ? null : b.key)}>
              <span className={`badge ${b.priority === 'Low' ? 'muted' : b.priority === 'Medium' ? 'warn' : 'bad'}`}>{b.priority}</span>
              <span className="ts-bug-title">{b.title}</span>
              <span className="chip">{b.source}</span>
              <span className="muted">{open === b.key ? '▾' : '▸'}</span>
            </button>
            {open === b.key && (
              <div className="ts-bug-body">
                {b.note && <div className="banner">{b.note}</div>}
                <dl>
                  <dt>Summary</dt><dd>{b.summary}</dd>
                  <dt>Component</dt><dd>{b.component}</dd>
                  <dt>Environment</dt><dd>{Object.entries(b.environment).map(([k, v]) => `${k}: ${v}`).join(' · ')}</dd>
                  <dt>Steps to reproduce</dt><dd><ol>{b.steps.map((s) => <li key={s}>{s}</li>)}</ol></dd>
                  <dt>Expected</dt><dd>{b.expected}</dd>
                  <dt>Actual</dt><dd className="txt-bad">{b.actual}</dd>
                  <dt>References</dt><dd className="mono" style={{ fontSize: 12 }}>{Object.entries(b.references).map(([k, v]) => `${k}=${v}`).join('  ')}</dd>
                </dl>
                <button onClick={() => copy(b)}>{copied === b.key ? '✓ Copied' : 'Copy as Markdown (Jira)'}</button>
              </div>
            )}
          </div>
        ))}
      </div>
      <p className="muted" style={{ fontSize: 12, marginBottom: 0 }}>
        Reports are generated from deterministic results only (template, no AI) at {fmtDateTime(new Date().toISOString())}. Nothing is posted anywhere – copy or download to raise them.
      </p>
    </div>
  );
}

const fmtRange = (from: string, to: string) => (from === to ? from : `${from} → ${to}`);

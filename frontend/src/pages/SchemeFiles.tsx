import { Fragment, useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { ErrorBox } from '../components';
import { checkNotes, downloadCsv } from '../download';
import { CandsFileButton, FileTxn, FileTxns } from '../candsFiles';
import { fmtTime, istDate } from '../format';

type Check = { rule: string; ok: boolean; detail: string };
type FileView = {
  id: string; generationDate: string | null; generatedAt: string | null; fileName: string; fileStatus: string;
  fileFlag: string; fileTime: string; direction: 'OUTGOING' | 'INCOMING'; expectedId?: string; expectedName?: string;
  status: 'OK' | 'FAILED' | 'UNEXPECTED' | 'ATTENTION' | 'INFO'; checks: Check[];
  salesDay?: string; transactionGroup?: string; txnCount?: number; txnAmount?: number; txns?: FileTxn[];
};
type DayItem = { id: string; name: string; expected: boolean; files: string[]; runs: number; status: string; note?: string; transactions?: number | null; salesDay?: string;
  defect?: { rule: string; reason: string }; bug?: { id: string; rule: string; status: string } };
type Day = { date: string; weekday: string; items: DayItem[]; unexpected: number; incoming: number; salesDay?: string; otherGroups?: Record<string, number> };
type PlanItem = { id: string; name: string; flag: string; daily: boolean; days: string[]; note?: string };
type Result = {
  state: 'READY' | 'ERROR' | 'NOT_CONFIGURED';
  error?: string; message?: string; environment?: string; fetchedAt?: string; source?: string; transactionsState?: string;
  summary?: Record<string, number>;
  days?: Day[]; files?: FileView[]; plan?: PlanItem[];
};

const SIZES = [25, 50, 100];
const ddmmyyyy = (iso?: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '');
const TONE: Record<string, string> = {
  OK: 'good', GENERATED: 'good', FAILED: 'bad', MISSING: 'bad', UNEXPECTED: 'warn', ATTENTION: 'warn',
  PENDING: 'muted', NOT_SCHEDULED: 'muted', NOT_NEEDED: 'muted', INFO: 'muted', CHECKING: 'muted',
};
const LABEL: Record<string, string> = {
  OK: 'Checked', GENERATED: 'Generated', FAILED: 'Failed', MISSING: 'Missing', UNEXPECTED: 'Not in plan',
  ATTENTION: 'Not processed', PENDING: 'Not yet today', NOT_SCHEDULED: 'Not scheduled', NOT_NEEDED: 'No sales – not needed', INFO: '—', CHECKING: 'Checking sales…',
};
const RULE: Record<string, string> = { STATUS: 'Status', FLAG: 'File flag', NAME_TIME: 'Time in name', PAIR: '.ipm / .blk pair', PLAN: 'Daily plan' };
const Badge = ({ s }: { s: string }) => <span className={`badge ${TONE[s] ?? 'muted'}`}>{LABEL[s] ?? s}</span>;

/** The bug a day's planned file raised (or why it could not be raised), linked to its Exceptions record. */
function BugLink({ it }: { it: DayItem }) {
  const b = it.bug;
  if (!b) return <small className="sf-bug" title={it.defect?.reason}>✕ {it.defect?.reason}</small>;
  const label = b.status === 'OPEN' ? 'Bug raised' : b.status === 'FALSE_POSITIVE' ? 'Marked false positive' : b.status === 'ACKNOWLEDGED' ? 'Bug acknowledged' : 'Bug';
  return <Link className={`sf-bug ${b.status === 'OPEN' ? '' : 'quiet'}`} title={it.defect?.reason} to={`/exceptions?module=OUTGOING_FILES&ruleId=${encodeURIComponent(b.rule)}`}>✕ {label}</Link>;
}

/** C&S Scheme Files (read-only from the C&S API) with the daily outgoing-file check. */
export default function SchemeFiles() {
  const [params, setParams] = useSearchParams();
  const today = istDate(0);
  const from = params.get('from') || istDate(6);
  const to = params.get('to') || today;
  const dir = params.get('dir') || 'OUTGOING';
  const flag = params.get('flag') || '';
  const page = Number(params.get('page') || 0);
  const size = SIZES.includes(Number(params.get('size'))) ? Number(params.get('size')) : 25;

  const [data, setData] = useState<Result | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [open, setOpen] = useState<string | null>(null);

  const set = (patch: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
    if (!('page' in patch)) next.delete('page');
    setParams(next);
  };

  const load = (refresh = false) => {
    setBusy(true);
    setError(null);
    get<Result>(`/api/cands-api/scheme-files${qs({ from, to, refresh: refresh ? 'true' : undefined })}`)
      .then(setData)
      .catch((e) => setError((e as Error).message))
      .finally(() => setBusy(false));
  };
  useEffect(() => load(), [from, to]);
  // the C&S sales behind the counts load in the background: look again until they are in
  useEffect(() => {
    if (data?.state !== 'READY' || data.transactionsState !== 'LOADING') return;
    const t = setTimeout(() => load(), 10000);
    return () => clearTimeout(t);
  }, [data]);

  const s = data?.summary ?? {};
  const files = (data?.files ?? []).filter((f) => (dir === 'ALL' || f.direction === dir) && (!flag || f.fileFlag === flag));
  const flags = Array.from(new Set((data?.files ?? []).map((f) => f.fileFlag).filter(Boolean))).sort();
  const pages = Math.max(1, Math.ceil(files.length / size));
  const shown = files.slice(page * size, (page + 1) * size);
  const columns = (data?.plan ?? []).filter((p) => p.daily || (data?.days ?? []).some((d) => d.items.some((i) => i.id === p.id)));

  return (
    <>
      <div className="pay-top">
        <h1>Scheme Files</h1>
        <div className="pay-toggle" role="group" aria-label="Incoming or outgoing files">
          {[['OUTGOING', 'Outgoing'], ['INCOMING', 'Incoming'], ['ALL', 'All']].map(([k, l]) => (
            <button key={k} type="button" className={dir === k ? 'on' : ''} onClick={() => set({ dir: k === 'OUTGOING' ? '' : k, flag: '' })}>
              {dir === k && '✓ '}{l}
            </button>
          ))}
        </div>
      </div>

      <section className="ae-card pay-card">
        <div className="pay-filters">
          <label className="ff"><span>Generation date from</span><input type="date" value={from} max={to} onChange={(e) => set({ from: e.target.value })} /></label>
          <label className="ff"><span>to</span><input type="date" value={to} min={from} max={today} onChange={(e) => set({ to: e.target.value })} /></label>
          <label className="ff"><span>File type</span>
            <select value={flag} onChange={(e) => set({ flag: e.target.value })}>
              <option value="">All</option>
              {flags.map((f) => <option key={f}>{f}</option>)}
            </select>
          </label>
          <button type="button" className="ae-btn" disabled={busy} onClick={() => load(true)}>{busy ? 'Reading…' : '⟳ Refresh'}</button>
          <button type="button" className="ae-btn dl" disabled={!files.length} title="Download the files listed below (with the filters applied) as a CSV for Excel"
            onClick={() => downloadCsv(`scheme-files_${from}_${to}.csv`, ['Generated', 'File name', 'Direction', 'File group', 'Expected file', 'C&S status', 'Check', 'Check details'],
              files.map((f) => [fmtTime(f.generatedAt), f.fileName, f.direction, f.fileFlag, f.expectedName ?? '', f.fileStatus, LABEL[f.status] ?? f.status, checkNotes(f.checks)]))}>⤓ Download</button>
        </div>

        <ErrorBox error={error || (data?.state === 'ERROR' ? data.error ?? 'C&S API error' : null)} />
        {data?.state === 'NOT_CONFIGURED' && <p className="muted">{data.message}</p>}
        {busy && <div className="loading-bar"><i /></div>}

        {data?.state === 'READY' && (
          <>
            <div className="ov-stats sf-stats">
              <div><span>Outgoing generated</span><b>{s.generated ?? 0}</b><small>expected files found and checked</small></div>
              <div className={s.missing ? 'bad' : ''}><span>Missing</span><b>{s.missing ?? 0}</b><small>expected, not generated</small></div>
              <div className={s.failed ? 'bad' : ''}><span>Failed checks</span><b>{s.failed ?? 0}</b><small>status, time or pair wrong</small></div>
              <div><span>Not yet today</span><b>{s.pending ?? 0}</b><small>{today === to ? 'expected later today' : 'only for today'}</small></div>
              <div className={s.unexpected ? 'warn' : ''}><span>Not in plan</span><b>{s.unexpected ?? 0}</b><small>outgoing files not expected</small></div>
              <div className={s.bugs ? 'bad' : ''}><span>Bugs raised</span><b>{s.bugs ?? 0}</b><small>{s.bugs ? <Link to="/exceptions?module=OUTGOING_FILES&status=OPEN">open in Exceptions ›</Link> : 'file vs yesterday\'s sales'}</small></div>
              <div className={s.incomingAttention ? 'warn' : ''}><span>Incoming not processed</span><b>{s.incomingAttention ?? 0}</b><small>of {s.incomingFiles ?? 0} incoming files</small></div>
            </div>

            {dir !== 'INCOMING' && (
              <>
                <h3 className="sf-h">Daily outgoing check</h3>
                <div className="ae-table-wrap">
                  <table className="ae-table pay-table sf-days">
                    <thead>
                      <tr>
                        <th>Generation Date</th>
                        {columns.map((c) => <th key={c.id} title={c.note ?? ''}>{c.name}{!c.daily && <small> (when present)</small>}</th>)}
                        <th>Not in plan</th>
                        <th title="Eligible sales of the day before in C&amp;S file groups that no planned file covers">Other file groups (sales)</th>
                      </tr>
                    </thead>
                    <tbody>
                      {(data.days ?? []).map((d) => (
                        <tr key={d.date}>
                          <td>{ddmmyyyy(d.date)} <span className="muted">{d.weekday}</span></td>
                          {columns.map((c) => {
                            const it = d.items.find((i) => i.id === c.id);
                            return (
                              <td key={c.id} title={[...(it?.files ?? []), it?.note ?? ''].filter(Boolean).join('\n')}>
                                {it ? <><Badge s={it.status} />{it.runs > 1 && <small className="muted"> ×{it.runs}</small>}{it.transactions != null ? <small className="sf-sales" title={`C&S ${c.name.startsWith('Visa') ? 'Visa' : 'Mastercard'} transactions of ${ddmmyyyy(it.salesDay)} (PRESENTMENT; SUCCESS or AUTHORIZED) that this file carries`}><b>{it.transactions}</b> txn{it.transactions === 1 ? '' : 's'} <span className="muted">· {ddmmyyyy(it.salesDay).slice(0, 5)}</span></small>
                                  : data.transactionsState === 'LOADING' && <small className="muted sf-sales">counting txns…</small>}{it.defect && <BugLink it={it} />}</> : <span className="muted">–</span>}
                              </td>
                            );
                          })}
                          <td>{d.unexpected ? <Badge s="UNEXPECTED" /> : <span className="muted">–</span>}</td>
                          <td className="sf-other">{d.otherGroups && Object.keys(d.otherGroups).length ? Object.entries(d.otherGroups).map(([g, n]) => `${g} ${n}`).join(' · ') : <span className="muted">–</span>}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </>
            )}

            <h3 className="sf-h">Files <span className="muted">({files.length})</span></h3>
            <div className="ae-table-wrap">
              <table className="ae-table pay-table">
                <thead>
                  <tr><th>Generation Date</th><th>File Name</th><th>File Status</th><th>File Flag</th><th>File Time</th><th className="dl-col">Report</th></tr>
                </thead>
                <tbody>
                  {shown.map((f) => (
                    <Fragment key={f.id + f.fileName}>
                      <tr className={f.checks.length || f.txns ? 'ae-row' + (open === f.id ? ' open' : '') : ''}
                          onClick={() => (f.checks.length || f.txns) && setOpen(open === f.id ? null : f.id)}>
                        <td>{f.checks.length || f.txns ? <span className="ae-caret">›</span> : <span className="ae-caret" />}{ddmmyyyy(f.generationDate)}</td>
                        <td className="mono">{f.fileName}{!['OK', 'INFO'].includes(f.status) && <> <Badge s={f.status} /></>}{f.txnCount != null && <small className="muted ft-count">{f.txnCount} txn{f.txnCount === 1 ? '' : 's'}</small>}</td>
                        <td>{f.fileStatus}</td>
                        <td>{f.fileFlag}</td>
                        <td>{f.fileTime}</td>
                        <td className="dl-col"><CandsFileButton date={f.generationDate} name={f.fileName} flag={f.fileFlag} /></td>
                      </tr>
                      {open === f.id && (
                        <tr className="ae-detail">
                          <td colSpan={6}>
                            <ul className="sf-checks">
                              {f.expectedName && <li className="muted">Expected file: {f.expectedName}</li>}
                              {f.checks.map((c) => (
                                <li key={c.rule}><span className={c.ok ? 'sf-ok' : 'sf-bad'}>{c.ok ? '✓' : '✗'}</span> <b>{RULE[c.rule] ?? c.rule}</b> – {c.detail}</li>
                              ))}
                            </ul>
                            <FileTxns txns={f.txns} count={f.txnCount} amount={f.txnAmount} salesDay={f.salesDay}
                              caption={f.transactionGroup && f.salesDay ? `${f.transactionGroup} sales of ${ddmmyyyy(f.salesDay)} (PRESENTMENT; SUCCESS or AUTHORIZED)` : undefined} />
                          </td>
                        </tr>
                      )}
                    </Fragment>
                  ))}
                  {!files.length && <tr><td colSpan={6} className="ae-empty">No files in these dates.</td></tr>}
                </tbody>
              </table>
            </div>

            {files.length > 0 && (
              <div className="mpager">
                <label className="mpager-size">
                  Items per page:
                  <select value={size} onChange={(e) => set({ size: e.target.value === '25' ? '' : e.target.value })}>
                    {SIZES.map((n) => <option key={n} value={n}>{n}</option>)}
                  </select>
                </label>
                <span className="mpager-range">{page * size + 1} – {Math.min(files.length, (page + 1) * size)} of {files.length}</span>
                <span className="mpager-nav">
                  <button type="button" aria-label="First page" disabled={page === 0} onClick={() => set({ page: '' })}>|‹</button>
                  <button type="button" aria-label="Previous page" disabled={page === 0} onClick={() => set({ page: page > 1 ? String(page - 1) : '' })}>‹</button>
                  <button type="button" aria-label="Next page" disabled={page + 1 >= pages} onClick={() => set({ page: String(page + 1) })}>›</button>
                  <button type="button" aria-label="Last page" disabled={page + 1 >= pages} onClick={() => set({ page: String(pages - 1) })}>›|</button>
                </span>
              </div>
            )}

            <details className="ae-note"><summary>About this check</summary><p>
              Read-only from the C&amp;S API ({data.environment}){data.fetchedAt ? ` · read ${fmtTime(data.fetchedAt)}` : ''}.
              Daily plan: {data.source}. Transaction counts are the C&amp;S transactions of the day before (PRESENTMENT; SUCCESS or AUTHORIZED) per file group
              {data.transactionsState === 'LOADING' ? ' – still loading; the page updates by itself' : ''}; Mastercard and domestic off-us files are needed only when there were such sales, Visa every day. Checks: status is OUTGOINGFILE_GENERATED_SUCCESSFULLY, flag matches the scheme,
              the time in the file name (yyDDDHH_mm) equals the generation time and File Time, and every .ipm has its .blk.
              {Array.from(new Set((data.plan ?? []).map((p) => p.note).filter(Boolean))).map((n) => ` ${n}.`)}
            </p></details>
          </>
        )}
      </section>
    </>
  );
}

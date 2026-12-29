import { Fragment, useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { ErrorBox } from '../components';
import { checkNotes, downloadCsv } from '../download';
import { CandsFileButton, FileTxn, FileTxns } from '../candsFiles';
import { fmtTime, istDate } from '../format';

type Check = { rule: string; ok: boolean; detail: string; info?: boolean };
type Report = {
  id: string; generationDate: string; generatedAt: string; fileName: string; reportType: string; fileStatus: string;
  fileTime: string; fileFlag?: string; status: 'OK' | 'FAILED'; checks: Check[];
  outgoingFiles?: string[]; txnCount?: number; txnAmount?: number; txns?: FileTxn[];
};
type Cell = { status: string; runs: number; files: string[] };
type Day = { date: string; weekday: string; reports: number; cells: Record<string, Cell> };
type TypeView = { type: string; daily: boolean; withOutgoingFile: string | null; daysSeen: number };
type Result = {
  state: 'READY' | 'ERROR' | 'NOT_CONFIGURED'; error?: string; message?: string; environment?: string; fetchedAt?: string;
  historyDays?: number; summary?: Record<string, number>; types?: TypeView[]; days?: Day[]; files?: Report[];
};

const SIZES = [25, 50, 100];
const ddmmyyyy = (iso?: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '');
const TONE: Record<string, string> = { OK: 'good', GENERATED: 'good', REGENERATED: 'warn', FAILED: 'bad', MISSING: 'bad', PENDING: 'muted', NOT_NEEDED: 'muted', NOT_DAILY: 'muted' };
const LABEL: Record<string, string> = {
  OK: 'Checked', FAILED: 'Failed', GENERATED: '✓', REGENERATED: '✓ again', MISSING: 'Missing', PENDING: 'Not yet', NOT_NEEDED: 'No file', NOT_DAILY: '–',
};
const RULE: Record<string, string> = { STATUS: 'Status', NAME_TIME: 'Date / time in name', OUTGOING_FILE: 'Outgoing file that day' };

/** C&S Transactions → Reports (read-only from the C&S API) with a daily check learned from the report history. */
export default function Reports() {
  const [params, setParams] = useSearchParams();
  const today = istDate(0);
  const from = params.get('from') || istDate(6);
  const to = params.get('to') || today;
  const type = params.get('type') || '';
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
    get<Result>(`/api/cands-api/reports${qs({ from, to, refresh: refresh ? 'true' : undefined })}`)
      .then(setData).catch((e) => setError((e as Error).message)).finally(() => setBusy(false));
  };
  useEffect(() => load(), [from, to]);

  const s = data?.summary ?? {};
  const types = data?.types ?? [];
  const files = (data?.files ?? []).filter((f) => !type || f.reportType === type);
  const pages = Math.max(1, Math.ceil(files.length / size));
  const shown = files.slice(page * size, (page + 1) * size);

  return (
    <>
      <div className="pay-top"><h1>Reports</h1></div>
      <section className="ae-card pay-card">
        <div className="pay-filters">
          <label className="ff"><span>Generation date from</span><input type="date" value={from} max={to} onChange={(e) => set({ from: e.target.value })} /></label>
          <label className="ff"><span>to</span><input type="date" value={to} min={from} max={today} onChange={(e) => set({ to: e.target.value })} /></label>
          <label className="ff"><span>Report</span>
            <select value={type} onChange={(e) => set({ type: e.target.value })}>
              <option value="">All reports</option>
              {types.map((t) => <option key={t.type}>{t.type}</option>)}
            </select>
          </label>
          <button type="button" className="ae-btn" disabled={busy} onClick={() => load(true)}>{busy ? 'Reading…' : '⟳ Refresh'}</button>
          <button type="button" className="ae-btn dl" disabled={!files.length} title="Download the files listed below (with the filters applied) as a CSV for Excel"
            onClick={() => downloadCsv(`reports_${from}_${to}.csv`, ['Generated', 'File name', 'Report', 'C&S status', 'Check', 'Check details'],
              files.map((f) => [fmtTime(f.generatedAt), f.fileName, f.reportType, f.fileStatus, LABEL[f.status] ?? f.status, checkNotes(f.checks)]))}>⤓ Download</button>
        </div>
        <ErrorBox error={error || (data?.state === 'ERROR' ? data.error ?? 'C&S API error' : null)} />
        {data?.state === 'NOT_CONFIGURED' && <p className="muted">{data.message}</p>}
        {busy && <div className="loading-bar"><i /></div>}

        {data?.state === 'READY' && (
          <>
            <div className="ov-stats sf-stats bdf-stats">
              <div><span>Reports generated</span><b>{s.reports ?? 0}</b><small>{s.types ?? 0} report types</small></div>
              <div><span>Daily reports</span><b>{s.dailyTypes ?? 0}</b><small>seen on ≥80% of the last {data.historyDays} days</small></div>
              <div className={s.missing ? 'bad' : ''}><span>Missing</span><b>{s.missing ?? 0}</b><small>daily report not generated</small></div>
              <div className={s.failed ? 'bad' : ''}><span>Failed checks</span><b>{s.failed ?? 0}</b><small>status, name time or outgoing file</small></div>
              <div className={s.regenerated ? 'warn' : ''}><span>Generated again</span><b>{s.regenerated ?? 0}</b><small>same report twice in a day</small></div>
            </div>

            <h3 className="sf-h">Daily check</h3>
            <div className="ae-table-wrap">
              <table className="ae-table pay-table sf-days rp-grid">
                <thead>
                  <tr>
                    <th>Report</th>
                    {(data.days ?? []).map((d) => <th key={d.date}>{ddmmyyyy(d.date).slice(0, 5)} <span className="muted">{d.weekday}</span></th>)}
                  </tr>
                </thead>
                <tbody>
                  {types.map((t) => (
                    <tr key={t.type}>
                      <td>
                        <a href="#" onClick={(e) => { e.preventDefault(); set({ type: t.type }); }}>{t.type}</a>
                        <small className="muted"> {t.withOutgoingFile ? `with ${t.withOutgoingFile} file` : t.daily ? 'daily' : `${t.daysSeen} d`}</small>
                      </td>
                      {(data.days ?? []).map((d) => {
                        const c = d.cells[t.type];
                        return (
                          <td key={d.date} title={c?.files.join('\n') ?? ''}>
                            {c ? <span className={`badge ${TONE[c.status] ?? 'muted'}`}>{LABEL[c.status] ?? c.status}</span> : '–'}
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            <h3 className="sf-h">Reports <span className="muted">({files.length})</span>{type && <button type="button" className="ae-link" onClick={() => set({ type: '' })}>Show all</button>}</h3>
            <div className="ae-table-wrap">
              <table className="ae-table pay-table">
                <thead><tr><th>Generation Date</th><th>File Name</th><th>File Status</th><th>File Time</th><th className="dl-col">Report</th></tr></thead>
                <tbody>
                  {shown.map((f) => (
                    <Fragment key={f.id}>
                      <tr className={'ae-row' + (open === f.id ? ' open' : '')} onClick={() => setOpen(open === f.id ? null : f.id)}>
                        <td><span className="ae-caret">›</span>{ddmmyyyy(f.generationDate)}</td>
                        <td className="mono">{f.fileName}{!['OK', 'INFO'].includes(f.status) && <> <span className={`badge ${TONE[f.status]}`}>{LABEL[f.status]}</span></>}{f.txnCount != null && <small className="muted ft-count">{f.txnCount} txn{f.txnCount === 1 ? '' : 's'}</small>}</td>
                        <td>{f.fileStatus}</td>
                        <td>{f.fileTime}</td>
                        <td className="dl-col"><CandsFileButton date={f.generationDate} name={f.fileName} flag={f.fileFlag} /></td>
                      </tr>
                      {open === f.id && (
                        <tr className="ae-detail"><td colSpan={5}>
                          <ul className="sf-checks">
                            {f.checks.map((c) => <li key={c.rule}><span className={c.ok ? 'sf-ok' : c.info ? 'muted' : 'sf-bad'}>{c.ok ? '✓' : c.info ? '·' : '✗'}</span> <b>{RULE[c.rule] ?? c.rule}</b> – {c.detail}</li>)}
                          </ul>
                          <FileTxns txns={f.txns} count={f.txnCount} amount={f.txnAmount}
                            caption={f.outgoingFiles?.length ? `carried by ${f.outgoingFiles.join(', ')}` : undefined} />
                        </td></tr>
                      )}
                    </Fragment>
                  ))}
                  {!files.length && <tr><td colSpan={5} className="ae-empty">No reports in these dates.</td></tr>}
                </tbody>
              </table>
            </div>
            {files.length > 0 && (
              <div className="mpager">
                <label className="mpager-size">Items per page:
                  <select value={size} onChange={(e) => set({ size: e.target.value === '25' ? '' : e.target.value })}>{SIZES.map((n) => <option key={n} value={n}>{n}</option>)}</select>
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
              Read-only from the C&amp;S API ({data.environment}){data.fetchedAt ? ` · read ${fmtTime(data.fetchedAt)}` : ''}. No report schedule is assumed:
              a report counts as daily when C&amp;S generated it on at least 80% of the {data.historyDays} days before (including the {14} days before the range).
              MC / Visa outgoing reports are expected only on days with an MC / Visa outgoing scheme file.
            </p></details>
          </>
        )}
      </section>
    </>
  );
}

import { Fragment, useEffect, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { ErrorBox } from '../components';
import { fmtTime } from '../format';

type Check = { rule: string; ok: boolean; detail: string };
type BdfFile = {
  id: string; fileName: string; fileDate: string; fileProcessedDateTime: string; isBdfGenerated: boolean | null;
  reportDate: string | null; daysAfterReportDate: number | null; copy: number | null; timesProcessed: number;
  status: 'OK' | 'REPEATED' | 'FAILED' | 'NOT_GENERATED'; checks: Check[];
};
type Result = {
  state: 'READY' | 'ERROR' | 'NOT_CONFIGURED';
  error?: string; message?: string; environment?: string; fetchedAt?: string;
  summary?: Record<string, number>; files?: BdfFile[];
};

const SIZES = [25, 50, 100];
const ddmmyyyy = (iso?: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '');
const dt = (v?: string | null) => (v ? `${ddmmyyyy(v)} ${v.slice(11, 16)}` : '');
const TONE: Record<string, string> = { OK: 'good', REPEATED: 'warn', FAILED: 'bad', NOT_GENERATED: 'bad' };
const LABEL: Record<string, string> = { OK: 'Checked', REPEATED: 'Processed again', FAILED: 'Date mismatch', NOT_GENERATED: 'BDF not generated' };
const RULE: Record<string, string> = { BDF_GENERATED: 'BDF generated', PROCESSED_ON_FILE_DATE: 'Processed on file date', ONCE: 'Processed once' };

/** C&S Utilities → UPI Processing Summary BDF (read-only from the C&S API) with checks. */
export default function UpiBdf() {
  const [params, setParams] = useSearchParams();
  const from = params.get('from') || '';
  const to = params.get('to') || '';
  const show = params.get('show') || '';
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
    get<Result>(`/api/cands-api/upi-bdf${qs({ from: from || undefined, to: to || undefined, refresh: refresh ? 'true' : undefined })}`)
      .then(setData)
      .catch((e) => setError((e as Error).message))
      .finally(() => setBusy(false));
  };
  useEffect(() => load(), [from, to]);

  const s = data?.summary ?? {};
  const files = (data?.files ?? []).filter((f) => !show || f.status === show);
  const pages = Math.max(1, Math.ceil(files.length / size));
  const shown = files.slice(page * size, (page + 1) * size);
  const tile = (key: string, label: string, value: number | undefined, small: string, tone = '') => (
    <div className={`${tone}${show === key ? ' sel' : ''}`} role="button" tabIndex={0}
         onClick={() => set({ show: show === key || !key ? '' : key })} title="Show these files">
      <span>{label}</span><b>{value ?? 0}</b><small>{small}</small>
    </div>
  );

  return (
    <>
      <div className="pay-top"><h1>UPI Processing Summary BDF</h1></div>
      <section className="ae-card pay-card">
        <div className="pay-filters">
          <label className="ff"><span>File date from</span><input type="date" value={from} max={to || undefined} onChange={(e) => set({ from: e.target.value })} /></label>
          <label className="ff"><span>to</span><input type="date" value={to} min={from || undefined} onChange={(e) => set({ to: e.target.value })} /></label>
          <label className="ff"><span>Show</span>
            <select value={show} onChange={(e) => set({ show: e.target.value })}>
              <option value="">All files</option>
              {Object.entries(LABEL).map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
          <button type="button" className="ae-btn" disabled={busy} onClick={() => load(true)}>{busy ? 'Reading…' : '⟳ Refresh'}</button>
          {(from || to || show) && <button type="button" className="ae-link" onClick={() => setParams(new URLSearchParams())}>Clear</button>}
        </div>

        <ErrorBox error={error || (data?.state === 'ERROR' ? data.error ?? 'C&S API error' : null)} />
        {data?.state === 'NOT_CONFIGURED' && <p className="muted">{data.message}</p>}
        {busy && <div className="loading-bar"><i /></div>}

        {data?.state === 'READY' && (
          <>
            <div className="ov-stats sf-stats bdf-stats">
              {tile('', 'Files processed', s.files, from || to ? 'in these file dates' : 'all files in C&S')}
              {tile('OK', 'BDF generated', s.bdfGenerated, 'isBdfGenerated = true')}
              {tile('NOT_GENERATED', 'BDF not generated', s.bdfNotGenerated, 'needs follow-up', s.bdfNotGenerated ? 'bad' : '')}
              {tile('FAILED', 'Processed on another day', s.processedOtherDay, 'file date ≠ processed date', s.processedOtherDay ? 'bad' : '')}
              {tile('REPEATED', 'Processed again', s.repeated, 'same report, numbered copies', s.repeated ? 'warn' : '')}
            </div>

            <div className="ae-table-wrap">
              <table className="ae-table pay-table">
                <thead>
                  <tr><th>File Date</th><th>File Name</th><th>Processed Date Time</th><th>BDF Generated</th><th>Report date (in name)</th><th>Check</th></tr>
                </thead>
                <tbody>
                  {shown.map((f) => (
                    <Fragment key={f.id}>
                      <tr className={'ae-row' + (open === f.id ? ' open' : '')} onClick={() => setOpen(open === f.id ? null : f.id)}>
                        <td><span className="ae-caret">›</span>{ddmmyyyy(f.fileDate)}</td>
                        <td className="mono">{f.fileName}</td>
                        <td>{dt(f.fileProcessedDateTime)}</td>
                        <td>{f.isBdfGenerated == null ? '–' : f.isBdfGenerated ? 'Yes' : <b className="sf-bad">No</b>}</td>
                        <td>
                          {ddmmyyyy(f.reportDate)}
                          {f.daysAfterReportDate != null && f.daysAfterReportDate > 0 && <small className="muted"> · processed {f.daysAfterReportDate} d later</small>}
                        </td>
                        <td>
                          <span className={`badge ${TONE[f.status] ?? 'muted'}`}>{LABEL[f.status] ?? f.status}</span>
                          {f.timesProcessed > 1 && <small className="muted"> ×{f.timesProcessed}</small>}
                        </td>
                      </tr>
                      {open === f.id && (
                        <tr className="ae-detail">
                          <td colSpan={6}>
                            <ul className="sf-checks">
                              {f.checks.map((c) => (
                                <li key={c.rule}><span className={c.ok ? 'sf-ok' : 'sf-bad'}>{c.ok ? '✓' : '✗'}</span> <b>{RULE[c.rule] ?? c.rule}</b> – {c.detail}</li>
                              ))}
                            </ul>
                          </td>
                        </tr>
                      )}
                    </Fragment>
                  ))}
                  {!files.length && <tr><td colSpan={6} className="ae-empty">No files.</td></tr>}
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
              Read-only from the C&amp;S API ({data.environment}), C&amp;S Utilities → UPI Processing Summary BDF
              {data.fetchedAt ? ` · read ${fmtTime(data.fetchedAt)}` : ''}. "Processed again" means the same payout report
              (file name without its copy number, e.g. "… 1.csv" / "… 2.csv") was processed more than once – confirm whether that is expected.
            </p></details>
          </>
        )}
      </section>
    </>
  );
}

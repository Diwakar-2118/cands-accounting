import { Fragment, useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { txnBase } from '../txnLinks';
import { ErrorBox } from '../components';
import { checkNotes, downloadCsv } from '../download';
import { CandsFileButton } from '../candsFiles';
import { fmtTime, groupDigits, istDate } from '../format';

type Check = { rule: string; ok: boolean; detail: string; info?: boolean };
type Txn = { id: string; rrn: string; sale: string | null; released: string | null; status: string; net: string };
type PFile = {
  id: string; generationDate: string; generatedAt: string; fileName: string; kind: string;
  merchantNumber: string | null; merchantName: string | null; direction: string | null; fileStatus: string; fileFlag?: string; fileTime: string;
  txnCount?: number; txnAmount?: string; txns?: Txn[]; status: 'OK' | 'FAILED' | 'UNMATCHED'; checks: Check[];
};
type Payout = { merchantNumber: string; merchantName: string; direction: string; paymentDate: string; paymentStatus: string; count: number; netAmount: string; rrn?: string | null };
type Day = { date: string; weekday: string; holiday?: string | null; cells: Record<string, { status: string; count: number; files: string[] }> };
type Result = {
  state: 'READY' | 'ERROR' | 'NOT_CONFIGURED'; error?: string; message?: string; environment?: string; fetchedAt?: string;
  payoutsState?: string; payoutSalesFrom?: string; summary?: Record<string, number | string>; files?: PFile[]; payoutsWithoutFile?: Payout[];
  dailyKinds?: string[]; days?: Day[];
};

const SIZES = [25, 50, 100];
const ddmmyyyy = (iso?: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '');
const rupees = (v?: string | number | null) => (v == null || v === '' ? '' : '₹' + groupDigits(Number(v).toFixed(2)));
const TONE: Record<string, string> = { OK: 'good', FAILED: 'bad', UNMATCHED: 'warn' };
const LABEL: Record<string, string> = { OK: 'Checked', FAILED: 'Failed', UNMATCHED: 'No C&S transactions' };
const KIND: Record<string, string> = {
  PAYMENT_FILE: 'Payment file', PAYMENT_ADVICE: 'Payment advice', GEFU: 'GEFU file', YESBANK_REPORT: 'YES Bank payment report',
  SMART_PAY_BDF: 'SMART_PAY BDF', SMART_PAY_BDF_SUMMARY: 'SMART_PAY BDF summary', SWITCH_BDF_SUMMARY: 'Switch BDF summary',
  MERCHANT_PAYOUT_REPORT: 'Merchant payout report (incoming)', OTHER: 'Other file',
};
const BANK = ['GEFU', 'YESBANK_REPORT', 'SMART_PAY_BDF', 'SMART_PAY_BDF_SUMMARY', 'SWITCH_BDF_SUMMARY', 'MERCHANT_PAYOUT_REPORT'];
const RULE: Record<string, string> = {
  STATUS: 'Status', NAME_TIME: 'Time in name', NAME_DATE: 'Date in name', ADVICE: 'Payment advice', PAYMENT_FILE: 'Payment file',
  TXNS: 'C&S transactions', PAIR: 'BDF / summary pair', REPEATED: 'Repeated file',
};
const DAY_TONE: Record<string, string> = { GENERATED: 'good', MISSING: 'bad', PENDING: 'warn', NOT_NEEDED: 'muted' };
const DAY_LABEL: Record<string, string> = { GENERATED: 'Generated', MISSING: 'Missing', PENDING: 'Pending', NOT_NEEDED: 'Bank holiday' };
const minus30 = (day: string) => { const d = new Date(day + 'T00:00:00Z'); d.setUTCDate(d.getUTCDate() - 30); return d.toISOString().slice(0, 10); };
const txnUrl = (rrn: string, day: string) => `${txnBase()}?${new URLSearchParams({ from: minus30(day), to: day, rrn })}`;
const dt = (iso?: string | null) => (iso ? `${ddmmyyyy(iso)} ${iso.slice(11, 16)}` : '–');

/** C&S Transactions → Payment Files (read-only from the C&S API), matched to the C&S payouts. */
export default function PaymentFiles() {
  const [params, setParams] = useSearchParams();
  const today = istDate(0);
  const from = params.get('from') || today;
  const to = params.get('to') || today;
  const kind = params.get('kind') || '';
  const show = params.get('show') || '';
  const mid = params.get('mid') || '';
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
    get<Result>(`/api/cands-api/payment-files${qs({ from, to, refresh: refresh ? 'true' : undefined })}`)
      .then(setData).catch((e) => setError((e as Error).message)).finally(() => setBusy(false));
  };
  useEffect(() => load(), [from, to]);
  // payouts load in the background on first use: ask again until they are there
  useEffect(() => {
    if (data?.state !== 'READY' || data.payoutsState === 'READY') return;
    const t = setTimeout(() => load(), 8000);
    return () => clearTimeout(t);
  }, [data]);

  const s = data?.summary ?? {};
  const files = (data?.files ?? []).filter((f) => (!kind || (kind === 'BANK' ? BANK.includes(f.kind) : f.kind === kind)) && (!show || f.status === show) && (!mid || (f.merchantNumber ?? '').includes(mid)));
  const pages = Math.max(1, Math.ceil(files.length / size));
  const shown = files.slice(page * size, (page + 1) * size);
  const without = data?.payoutsWithoutFile ?? [];

  return (
    <>
      <div className="pay-top">
        <h1>Payment Files</h1>
        <div className="pay-toggle" role="group" aria-label="File kind">
          {[['', 'All'], ['PAYMENT_FILE', 'Payment files'], ['PAYMENT_ADVICE', 'Payment advice'], ['BANK', 'GEFU / YES Bank / BDF']].map(([k, l]) => (
            <button key={k} type="button" className={kind === k ? 'on' : ''} onClick={() => set({ kind: k })}>{kind === k && '✓ '}{l}</button>
          ))}
        </div>
      </div>
      <section className="ae-card pay-card">
        <div className="pay-filters">
          <label className="ff"><span>Generation date from</span><input type="date" value={from} max={to} onChange={(e) => set({ from: e.target.value })} /></label>
          <label className="ff"><span>to</span><input type="date" value={to} min={from} max={today} onChange={(e) => set({ to: e.target.value })} /></label>
          <label className="ff"><span>Merchant number</span><input value={mid} onChange={(e) => set({ mid: e.target.value.trim() })} placeholder="MID contains…" /></label>
          <label className="ff"><span>Check</span>
            <select value={show} onChange={(e) => set({ show: e.target.value })}>
              <option value="">All</option>
              {Object.entries(LABEL).map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
          <button type="button" className="ae-btn" disabled={busy} onClick={() => load(true)}>{busy ? 'Reading…' : '⟳ Refresh'}</button>
          <button type="button" className="ae-btn dl" disabled={!files.length} title="Download the files listed below (with the filters applied) as a CSV for Excel"
            onClick={() => downloadCsv(`payment-files_${from}_${to}.csv`, ['Generated', 'File name', 'Kind', 'Merchant', 'Merchant name', 'Side', 'C&S transactions', 'Amount', 'C&S status', 'Check', 'Check details'],
              files.map((f) => [fmtTime(f.generatedAt), f.fileName, KIND[f.kind] ?? f.kind, f.merchantNumber, f.merchantName, f.direction, f.txnCount, f.txnAmount, f.fileStatus, LABEL[f.status] ?? f.status, checkNotes(f.checks)]))}>⤓ Download</button>
        </div>
        <ErrorBox error={error || (data?.state === 'ERROR' ? data.error ?? 'C&S API error' : null)} />
        {data?.state === 'NOT_CONFIGURED' && <p className="muted">{data.message}</p>}
        {(busy || (data?.state === 'READY' && data.payoutsState !== 'READY')) && <div className="loading-bar"><i /></div>}

        {data?.state === 'READY' && (
          <>
            <div className="ov-stats sf-stats">
              <div><span>Payment files</span><b>{s.paymentFiles ?? 0}</b><small>{s.credit ?? 0} credit · {s.debit ?? 0} debit</small></div>
              <div><span>Payment advice</span><b>{s.advices ?? 0}</b><small>{data.payoutsState === 'READY' ? `yesterday's sales ${rupees(s.adviceAmount as string)}` : 'reading C&S transactions…'}</small></div>
              <div><span>Paid in payment files</span><b>{rupees(s.fileAmount as string)}</b><small>{data.payoutsState === 'READY' ? 'net of the released transactions' : 'reading C&S transactions…'}</small></div>
              <div><span>GEFU / YES Bank / BDF</span><b>{s.bankFiles ?? 0}</b><small className={s.dailyMissing ? 'sf-bad' : ''}>{s.dailyMissing ? `${s.dailyMissing} missing on bank days` : 'all there on bank days'}</small></div>
              <div className={s.failed ? 'bad' : ''}><span>Failed checks</span><b>{s.failed ?? 0}</b><small>status, name time or date</small></div>
              <div className={s.unmatched ? 'warn' : ''}><span>No C&amp;S transactions</span><b>{s.unmatched ?? 0}</b><small>file with nothing to carry</small></div>
              <div className={s.payoutsWithoutFile ? 'bad' : ''}><span>Payout without file</span><b>{s.payoutsWithoutFile ?? 0}</b><small>completed release, no payment file</small></div>
            </div>

            <h3 className="sf-h">GEFU, YES Bank report and SMART_PAY BDF – daily</h3>
            <div className="ae-table-wrap">
              <table className="ae-table pay-table sf-days rp-grid">
                <thead>
                  <tr><th>File</th>{(data.days ?? []).map((d) => <th key={d.date} title={d.holiday ?? ''}>{ddmmyyyy(d.date).slice(0, 5)} <span className="muted">{d.weekday.slice(0, 3)}</span></th>)}</tr>
                </thead>
                <tbody>
                  {(data.dailyKinds ?? []).map((k) => (
                    <tr key={k}>
                      <td><a href="#" onClick={(e) => { e.preventDefault(); set({ kind: 'BANK' }); }}>{KIND[k] ?? k}</a></td>
                      {(data.days ?? []).map((d) => {
                        const c = d.cells[k];
                        return (
                          <td key={d.date} title={c?.files.length ? c.files.join('\n') : d.holiday ?? ''}>
                            {c ? <span className={`badge ${DAY_TONE[c.status] ?? 'muted'}`}>{DAY_LABEL[c.status] ?? c.status}{c.count > 1 ? ` ×${c.count}` : ''}</span> : '–'}
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            <h3 className="sf-h">Files <span className="muted">({files.length})</span></h3>
            <div className="ae-table-wrap">
              <table className="ae-table pay-table">
                <thead>
                  <tr><th>Generated</th><th>File Name</th><th>Kind</th><th>Merchant</th><th>Side</th><th>C&amp;S transactions</th><th className="dl-col">Report</th></tr>
                </thead>
                <tbody>
                  {shown.map((f) => (
                    <Fragment key={f.id}>
                      <tr className={'ae-row' + (open === f.id ? ' open' : '')} onClick={() => setOpen(open === f.id ? null : f.id)}>
                        <td><span className="ae-caret">›</span>{dt(f.generatedAt)}</td>
                        <td className="mono">{f.fileName}{!['OK', 'INFO'].includes(f.status) && <> <span className={`badge ${TONE[f.status]}`}>{LABEL[f.status]}</span></>}</td>
                        <td>{KIND[f.kind] ?? f.kind}</td>
                        <td>{f.merchantName ? <>{f.merchantName}<br /><small className="muted mono">{f.merchantNumber}</small></> : <span className="mono">{f.merchantNumber ?? '–'}</span>}</td>
                        <td>{f.direction === 'CREDIT' ? 'Credit' : f.direction === 'DEBIT' ? 'Debit' : '–'}</td>
                        <td>{f.txnAmount ? <>{rupees(f.txnAmount)} <small className="muted">· {f.txnCount} txns</small></> : <span className="muted">–</span>}</td>
                        <td className="dl-col"><CandsFileButton date={f.generationDate} name={f.fileName} flag={f.fileFlag} /></td>
                      </tr>
                      {open === f.id && (
                        <tr className="ae-detail"><td colSpan={7}>
                          <ul className="sf-checks">
                            {f.checks.map((c) => (
                              <li key={c.rule}><span className={c.ok ? 'sf-ok' : c.info ? 'muted' : 'sf-bad'}>{c.ok ? '✓' : c.info ? '·' : '✗'}</span> <b>{RULE[c.rule] ?? c.rule}</b> – {c.detail}{c.info && !c.ok ? ' (shown only)' : ''}</li>
                            ))}
                            {f.txns && f.txns.length > 0 && (
                              <li>
                                <table className="ae-sub">
                                  <thead><tr><th>Sale</th><th>Payout release</th><th>Status</th><th>Net</th><th /></tr></thead>
                                  <tbody>
                                    {f.txns.map((t) => (
                                      <tr key={t.id}>
                                        <td>{dt(t.sale)}</td><td>{dt(t.released)}</td><td>{t.status}</td><td>{rupees(t.net)}</td>
                                        <td>{t.rrn ? <Link onClick={(e) => e.stopPropagation()} to={txnUrl(t.rrn, f.generationDate)}>View transaction ›</Link> : <span className="muted">no RRN</span>}</td>
                                      </tr>
                                    ))}
                                  </tbody>
                                </table>
                                {(f.txnCount ?? 0) > f.txns.length && <small className="muted">first {f.txns.length} of {f.txnCount}</small>}
                              </li>
                            )}
                            {f.merchantNumber && f.direction && (
                              <li><Link onClick={(e) => e.stopPropagation()} to={`/payments?${new URLSearchParams({ from: data.payoutSalesFrom ?? from, to, merchant: f.merchantNumber, direction: f.direction === 'CREDIT' ? '' : f.direction, paymentDate: f.generationDate })}`}>Open the C&amp;S payouts of this merchant ›</Link></li>
                            )}
                          </ul>
                        </td></tr>
                      )}
                    </Fragment>
                  ))}
                  {!files.length && <tr><td colSpan={7} className="ae-empty">No payment files in these dates.</td></tr>}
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

            {without.length > 0 && (
              <>
                <h3 className="sf-h">C&amp;S payouts released (completed) that no payment file carried <span className="muted">({without.length})</span></h3>
                <div className="ae-table-wrap">
                  <table className="ae-table pay-table">
                    <thead><tr><th>Payment date</th><th>Merchant</th><th>Side</th><th>Status</th><th>Txns</th><th>Net amount</th></tr></thead>
                    <tbody>
                      {without.map((p, i) => (
                        <tr key={i}>
                          <td>{ddmmyyyy(p.paymentDate)} {p.paymentDate?.slice(11, 16)}</td>
                          <td>{p.merchantName}<br /><small className="muted mono">{p.merchantNumber}</small>{p.rrn && <> · <Link to={txnUrl(p.rrn, p.paymentDate.slice(0, 10))}>View transaction ›</Link></>}</td>
                          <td>{p.direction === 'CREDIT' ? 'Credit' : 'Debit'}</td>
                          <td>{p.paymentStatus}</td>
                          <td>{p.count}</td>
                          <td>{rupees(p.netAmount)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </>
            )}

            <details className="ae-note"><summary>About this check</summary><p>
              Read-only from the C&amp;S API ({data.environment}){data.fetchedAt ? ` · read ${fmtTime(data.fetchedAt)}` : ''}.
              A payment file (PaymentFile-&lt;MID&gt;-&lt;C|D&gt;, every 15 minutes) carries the merchant's C&amp;S transactions released that day up to the time
              in its name (release stamped up to 2 minutes after) and not in an earlier file; on the first bank day after a weekend or holiday that includes the releases of those days.
              A payment advice (payadv-…) carries the merchant's sales of the day before – on a bank day, all sales since the previous bank day.
              GEFU, the YES Bank payment report and the SMART_PAY BDF + summary are expected every day except bank holidays
              (Sundays, 2nd and 4th Saturdays and the holidays listed in cands/bank-holidays.yml); hover a Bank holiday cell for its reason.
              Transactions read from sales of {ddmmyyyy(data.payoutSalesFrom)}; file contents are not read.
            </p></details>
          </>
        )}
      </section>
    </>
  );
}

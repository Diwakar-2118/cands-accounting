import { useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { txnBase } from '../txnLinks';
import { ErrorBox } from '../components';
import { fmtTime, groupDigits, istDate } from '../format';

type Payment = {
  key: string; utr: string; paymentDate: string; paymentStatus: string; direction: string;
  merchantName: string; merchantNumber: string; count: number; netAmount: string; currency: string;
};
type Result = {
  state: 'LOADING' | 'READY' | 'ERROR' | 'NOT_CONFIGURED';
  live?: boolean;
  error?: string | null;
  message?: string;
  finishedAt?: string | null;
  total: number;
  rows: Payment[];
  withoutPaymentDate?: number;
};

const SIZES = [25, 50, 100];
const dt = (v: string) => {
  if (!v) return '';
  const [d, t] = v.split('T');
  return d.split('-').reverse().join('/') + (t ? ' ' + t.slice(0, 5) : '');
};

/** Merchant payments built from the C&S transactions: one row per merchant, payment release time and credit / debit. */
export default function Payments() {
  const [params, setParams] = useSearchParams();
  const today = istDate(0);
  const g = (k: string, d = '') => params.get(k) ?? d;
  const from = g('from', istDate(6));
  const to = g('to', today);
  const direction = g('direction', 'CREDIT');
  const page = Number(g('page', '0')) || 0;
  const size = SIZES.includes(Number(g('size'))) ? Number(g('size')) : 25;
  const [draft, setDraft] = useState({ merchant: g('merchant'), amount: g('amount'), ref: g('ref'), paymentDate: g('paymentDate') });
  const [data, setData] = useState<Result | null>(null);
  const [error, setError] = useState<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>();

  const set = (patch: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
    if (!('page' in patch)) next.delete('page');
    setParams(next);
  };
  const load = () => {
    clearTimeout(timer.current);
    get<Result>(`/api/cands-api/payments${qs({ from, to, direction, merchant: g('merchant') || undefined, amount: g('amount') || undefined,
      ref: g('ref') || undefined, paymentDate: g('paymentDate') || undefined, page, size })}`)
      .then((d) => {
        setData(d);
        setError(d.state === 'ERROR' ? d.error ?? 'Fetch failed' : null);
        const next = d.state === 'LOADING' ? 3000 : d.live ? 30_000 : 0;
        if (next) timer.current = setTimeout(load, next);
      })
      .catch((e) => setError((e as Error).message));
  };
  useEffect(() => {
    load();
    return () => clearTimeout(timer.current);
  }, [params.toString()]);

  const txnsUrl = (p: Payment) =>
    `${txnBase()}?${new URLSearchParams({ from, to, merchantNumber: p.merchantNumber, paymentReleaseDate: p.paymentDate, dbOrcrToMerchant: p.direction })}`;
  const total = data?.total ?? 0;
  const pages = Math.max(1, Math.ceil(total / size));

  return (
    <>
      <div className="pay-top">
        <h1>Payments</h1>
        <div className="pay-toggle" role="group" aria-label="Credit or debit to merchant">
          {['CREDIT', 'DEBIT'].map((d) => (
            <button key={d} type="button" className={direction === d ? 'on' : ''} onClick={() => set({ direction: d === 'CREDIT' ? '' : d })}>
              {direction === d && '✓ '}{d === 'CREDIT' ? 'Credit' : 'Debit'}
            </button>
          ))}
        </div>
      </div>

      <section className="ae-card pay-card">
        <form className="pay-filters" onSubmit={(e) => { e.preventDefault(); set(draft); }}>
          <label className="ff"><span>Transactions from</span><input type="date" value={from} max={to} onChange={(e) => set({ from: e.target.value })} /></label>
          <label className="ff"><span>to</span><input type="date" value={to} min={from} max={today} onChange={(e) => set({ to: e.target.value })} /></label>
          <label className="ff"><span>Merchant number</span><input value={draft.merchant} onChange={(e) => setDraft({ ...draft, merchant: e.target.value })} placeholder="MID" /></label>
          <label className="ff"><span>Payment amount</span><input value={draft.amount} inputMode="decimal" pattern="[0-9]+([.][0-9]{1,2})?" onChange={(e) => setDraft({ ...draft, amount: e.target.value })} placeholder="exact, e.g. 3245" /></label>
          <label className="ff"><span>Pmt ref (UTR)</span><input value={draft.ref} onChange={(e) => setDraft({ ...draft, ref: e.target.value })} placeholder="contains…" /></label>
          <label className="ff"><span>Payment date</span><input type="date" value={draft.paymentDate} onChange={(e) => setDraft({ ...draft, paymentDate: e.target.value })} /></label>
          <button type="submit" className="ae-btn">⌕ Search</button>
          <button type="button" className="ae-link" onClick={() => { setDraft({ merchant: '', amount: '', ref: '', paymentDate: '' }); setParams(new URLSearchParams({ from, to })); }}>Clear</button>
        </form>

        <ErrorBox error={error} />
        {data?.state === 'NOT_CONFIGURED' && <p className="muted">{data.message}</p>}
        {data?.state === 'LOADING' && <div className="loading-bar"><i /></div>}

        <div className="ae-table-wrap">
          <table className="ae-table pay-table">
            <thead>
              <tr><th>Payment date</th><th>Merchant Name</th><th>Merchant number</th><th>Total Count</th><th>Net Amount</th><th>Status</th><th>Payment ref (UTR)</th><th aria-label="Open" /></tr>
            </thead>
            <tbody>
              {(data?.rows ?? []).map((p) => (
                <tr key={p.key}>
                  <td style={{ whiteSpace: 'nowrap' }}>{dt(p.paymentDate)}</td>
                  <td>{p.merchantName}</td>
                  <td className="mono">{p.merchantNumber}</td>
                  <td>{p.count}</td>
                  <td style={{ whiteSpace: 'nowrap' }}>₹{groupDigits(Number(p.netAmount).toFixed(2))}</td>
                  <td><span className={`badge ${p.paymentStatus === 'COMPLETED' ? 'good' : p.paymentStatus === 'PENDING' ? 'warn' : 'muted'}`}>{p.paymentStatus || '—'}</span></td>
                  <td className="mono">{p.utr || <span className="muted">—</span>}</td>
                  <td><Link className="go-btn" to={txnsUrl(p)} title="Show the transactions of this payment" aria-label="Show transactions">›</Link></td>
                </tr>
              ))}
              {data?.state === 'READY' && total === 0 && <tr><td colSpan={8} className="ae-empty">No {direction.toLowerCase()} payments for transactions of these dates.</td></tr>}
            </tbody>
          </table>
        </div>

        {total > 0 && (
          <div className="mpager">
            <label className="mpager-size">Items per page:
              <select value={size} onChange={(e) => set({ size: e.target.value === '25' ? '' : e.target.value })}>
                {SIZES.map((n) => <option key={n} value={n}>{n}</option>)}
              </select>
            </label>
            <span className="mpager-range">{page * size + 1} – {Math.min(total, (page + 1) * size)} of {groupDigits(total)}</span>
            <span className="mpager-nav">
              <button type="button" aria-label="First page" disabled={page === 0} onClick={() => set({ page: '' })}>|‹</button>
              <button type="button" aria-label="Previous page" disabled={page === 0} onClick={() => set({ page: page > 1 ? String(page - 1) : '' })}>‹</button>
              <button type="button" aria-label="Next page" disabled={page + 1 >= pages} onClick={() => set({ page: String(page + 1) })}>›</button>
              <button type="button" aria-label="Last page" disabled={page + 1 >= pages} onClick={() => set({ page: String(pages - 1) })}>›|</button>
            </span>
          </div>
        )}
        <details className="ae-note"><summary>About this check</summary><p>
          Built from the C&amp;S transactions of {from} → {to}{data?.finishedAt ? ` (read ${fmtTime(data.finishedAt)})` : ''}: one payment = one merchant,
          payment release date-time and credit / debit. The C&amp;S payment reference number is not in the C&amp;S search data, so the UTR is shown when the
          transactions carry one. {data?.withoutPaymentDate ? `${groupDigits(data.withoutPaymentDate)} transactions have no payment release date yet.` : ''}
        </p></details>
      </section>
    </>
  );
}

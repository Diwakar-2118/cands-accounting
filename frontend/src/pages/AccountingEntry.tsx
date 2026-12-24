import { useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { ErrorBox } from '../components';
import { fmtTime, groupDigits, istDate } from '../format';

type Row = { date: string; description: string; debitCount: number; debit: string; creditCount: number; credit: string; balance: string };
type Result = {
  state: 'LOADING' | 'READY' | 'ERROR' | 'UNAVAILABLE' | 'NO_LEDGER';
  message?: string;
  error?: string | null;
  ledgers: string[];
  ledger?: string;
  source?: string;
  finishedAt?: string | null;
  ms?: number;
  total?: number;
  page?: number;
  rows?: Row[];
  totals?: { debitCount: number; debit: string; creditCount: number; credit: string; net: string };
  closingMovement?: string;
};

const SIZES = [25, 50, 100];
const rupees = (v?: string | null) => (v == null || v === '' ? '' : '₹' + groupDigits(Math.abs(Number(v)).toFixed(2)));
const drcr = (v?: string | null) => {
  if (v == null) return '';
  const n = Number(v);
  return n === 0 ? '₹0.00' : `${rupees(v)} ${n > 0 ? 'DR' : 'CR'}`;
};
const ddmmyyyy = (iso: string) => (iso ? iso.split('-').reverse().join('/') : '');

/** Accounting Entry: one ledger's postings per day and description, read-only from the accounting database. */
export default function AccountingEntry() {
  const [params, setParams] = useSearchParams();
  const today = istDate(0);
  const ledger = params.get('ledger') || '';
  const from = params.get('from') || today;
  const to = params.get('to') || today;
  const page = Number(params.get('page') || 0);
  const size = SIZES.includes(Number(params.get('size'))) ? Number(params.get('size')) : 25;

  const [draft, setDraft] = useState({ ledger, from, to });
  const [data, setData] = useState<Result | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const timer = useRef<ReturnType<typeof setTimeout>>();

  const set = (patch: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
    if (!('page' in patch)) next.delete('page');
    setParams(next);
  };

  const load = (refresh = false) => {
    clearTimeout(timer.current);
    get<Result>(`/api/accounting/entries${qs({ from, to, ledger: ledger || undefined, page, size, refresh: refresh ? 'true' : undefined })}`)
      .then((d) => {
        setData(d);
        setError(d.state === 'ERROR' ? d.error ?? 'Lookup failed' : d.state === 'UNAVAILABLE' ? d.message ?? null : null);
        if (d.state === 'LOADING') timer.current = setTimeout(load, 3000);
      })
      .catch((e) => setError((e as Error).message));
  };
  useEffect(() => {
    setDraft({ ledger, from, to });
    load();
    return () => clearTimeout(timer.current);
  }, [params.toString()]);

  const search = (e: React.FormEvent) => {
    e.preventDefault();
    set({ ledger: draft.ledger, from: draft.from, to: draft.to });
  };
  const clear = () => {
    setDraft({ ledger: '', from: today, to: today });
    setParams(new URLSearchParams());
  };

  const downloadCsv = async () => {
    setBusy(true);
    try {
      const all = await get<Result>(`/api/accounting/entries${qs({ from, to, ledger, page: 0, size: 1000 })}`);
      const esc = (v: unknown) => `"${String(v ?? '').replace(/"/g, '""')}"`;
      const lines = [['Txn Date', 'Description', 'Debit Count', 'Debit Amount', 'Credit Count', 'Credit Amount', 'Balance', 'DR/CR']]
        .concat((all.rows ?? []).map((r) => [ddmmyyyy(r.date), r.description, String(r.debitCount || ''), r.debitCount ? r.debit : '',
          String(r.creditCount || ''), r.creditCount ? r.credit : '', Math.abs(Number(r.balance)).toFixed(2), Number(r.balance) >= 0 ? 'DR' : 'CR']));
      const blob = new Blob([lines.map((l) => l.map(esc).join(',')).join('\r\n')], { type: 'text/csv' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = `accounting-entry_${ledger.replace(/[^A-Za-z0-9_]+/g, '-')}_${from}_${to}.csv`;
      a.click();
      URL.revokeObjectURL(a.href);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  const rows = data?.rows ?? [];
  const total = data?.total ?? 0;
  const pages = Math.max(1, Math.ceil(total / size));
  const ready = data?.state === 'READY' && !!ledger;
  const t = data?.totals;

  return (
    <>
      <div className="ae-hero">
        <h1>Accounting Entry</h1>
        <p>Record transactions accurately for clear, reliable financial reporting</p>
      </div>

      <section className="ae-card">
        <form className="ae-bar" onSubmit={search}>
          <label className="ae-field ae-ledger">
            <span>Ledger Name*</span>
            <select required value={draft.ledger} onChange={(e) => setDraft({ ...draft, ledger: e.target.value })}>
              <option value="" disabled>Select a ledger</option>
              {(data?.ledgers ?? []).map((l) => <option key={l}>{l}</option>)}
            </select>
          </label>
          <div className="ae-field">
            <span>Date Range</span>
            <div className="ae-range">
              <input type="date" aria-label="From date" value={draft.from} max={draft.to || today} onChange={(e) => setDraft({ ...draft, from: e.target.value })} />
              <i>–</i>
              <input type="date" aria-label="To date" value={draft.to} min={draft.from} max={today} onChange={(e) => setDraft({ ...draft, to: e.target.value })} />
            </div>
          </div>
          <button type="submit" className="ae-btn">⌕ Search</button>
          <button type="button" className="ae-link" onClick={clear}>Clear</button>
          <span className="ae-grow" />
          <button type="button" className="ae-btn" disabled={!ready || !total || busy} onClick={downloadCsv}>⤓ {busy ? 'Preparing…' : 'Download'}</button>
        </form>

        <ErrorBox error={error} />

        {!ledger ? (
          <p className="ae-empty">Select a ledger and a date range, then Search.</p>
        ) : (
          <>
            {data?.state === 'LOADING' && <div className="loading-bar"><i /></div>}
            <div className="ae-table-wrap">
              <table className="ae-table">
                <thead>
                  <tr>
                    <th>Txn Date</th><th>Description</th><th>Debit Count</th><th>Debit Amount</th>
                    <th>Credit Count</th><th>Credit Amount</th><th>Balance</th>
                  </tr>
                </thead>
                <tbody>
                  {ready && page === 0 && (
                    <tr className="ae-opening">
                      <td>{ddmmyyyy(from)}</td>
                      <td>Opening Balance</td>
                      <td /><td /><td /><td />
                      <td className="muted" title="Opening balances are not read from the accounting database yet; Balance below is the movement from the start of the range.">not read – balance shows movement</td>
                    </tr>
                  )}
                  {rows.map((r, i) => (
                    <tr key={r.date + r.description + i}>
                      <td>{ddmmyyyy(r.date)}</td>
                      <td>
                        <Link to={`/accounting-ledger?${new URLSearchParams({ from: r.date, to: r.date, description: r.description })}`} title="Open these entries in the General Ledger">
                          {r.description}
                        </Link>
                      </td>
                      <td>{r.debitCount || '-'}</td>
                      <td>{r.debitCount ? rupees(r.debit) : '-'}</td>
                      <td>{r.creditCount || '-'}</td>
                      <td>{r.creditCount ? rupees(r.credit) : '-'}</td>
                      <td className="ae-bal">{drcr(r.balance)}</td>
                    </tr>
                  ))}
                  {ready && total === 0 && (
                    <tr><td colSpan={7} className="ae-empty">No entries posted to this ledger in these dates.</td></tr>
                  )}
                </tbody>
                {ready && total > 0 && t && (
                  <tfoot>
                    <tr>
                      <td /><td>Total</td>
                      <td>{t.debitCount || '-'}</td><td>{t.debitCount ? rupees(t.debit) : '-'}</td>
                      <td>{t.creditCount || '-'}</td><td>{t.creditCount ? rupees(t.credit) : '-'}</td>
                      <td className="ae-bal">{drcr(data?.closingMovement)}</td>
                    </tr>
                  </tfoot>
                )}
              </table>
            </div>

            {ready && total > 0 && (
              <div className="mpager">
                <label className="mpager-size">
                  Items per page:
                  <select value={size} onChange={(e) => set({ size: e.target.value === '25' ? '' : e.target.value })}>
                    {SIZES.map((n) => <option key={n} value={n}>{n}</option>)}
                  </select>
                </label>
                <span className="mpager-range">{page * size + 1} – {Math.min(total, (page + 1) * size)} of {total}</span>
                <span className="mpager-nav">
                  <button type="button" aria-label="First page" disabled={page === 0} onClick={() => set({ page: '' })}>|‹</button>
                  <button type="button" aria-label="Previous page" disabled={page === 0} onClick={() => set({ page: page > 1 ? String(page - 1) : '' })}>‹</button>
                  <button type="button" aria-label="Next page" disabled={page + 1 >= pages} onClick={() => set({ page: String(page + 1) })}>›</button>
                  <button type="button" aria-label="Last page" disabled={page + 1 >= pages} onClick={() => set({ page: String(pages - 1) })}>›|</button>
                </span>
              </div>
            )}

            <p className="ae-note">
              Read-only from the accounting database{data?.finishedAt ? ` · read ${fmtTime(data.finishedAt)}` : ''}
              {data?.ms && data.ms > 20000 ? ` · took ${(data.ms / 1000).toFixed(0)} s (posting time is not indexed)` : ''}.
              Entries are assigned to the ledger by description and side using the posting rules{data?.source ? ` (${data.source})` : ''}.
              Balance is debit − credit from the start of the range (DR / CR); opening balances are not read yet.
            </p>
          </>
        )}
      </section>
    </>
  );
}

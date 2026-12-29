import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { tabHome, txnBase } from '../txnLinks';
import { Card, ErrorBox } from '../components';
import { fmtTime, groupDigits, istDate } from '../format';
import { AccountingBadge, AccountingEntries, type AccountingEntry } from './AccountingBadge';

type Txn = Record<string, string> & { accountingEntries?: AccountingEntry[] };
type Page = {
  state: 'LOADING' | 'READY' | 'ERROR' | 'NOT_CONFIGURED';
  live?: boolean;
  message?: string;
  environment?: string;
  error?: string | null;
  finishedAt?: string | null;
  total: number;
  page?: number;
  size?: number;
  rows: Txn[];
  summary?: {
    success: number;
    failed: number;
    other: number;
    total: number;
    inAccounting?: number;
    notInAccounting?: number;
    successAmount: Record<string, string>;
    failedAmount: Record<string, string>;
  };
  platforms?: string[];
  schemes?: string[];
  statuses?: string[];
  groups?: string[];
  fieldOptions?: Record<string, string[]>;
};

const PAGE_SIZES = [25, 50, 100, 200, 500];
const DEFAULT_SIZE = 25;

/** "Filter by" fields – only fields the C&S list actually carries (card number / BIN are never kept). */
const GROUPS = ['Transaction', 'Merchant', 'Processing', 'Payment'] as const;
const FIELD_FILTERS: { key: string; label: string; kind: 'text' | 'select' | 'amount'; group: (typeof GROUPS)[number]; hint?: string }[] = [
  { key: 'rrn', label: 'RRN', kind: 'text', group: 'Transaction', hint: 'Contains…' },
  { key: 'arn', label: 'ARN', kind: 'text', group: 'Transaction', hint: 'Contains…' },
  { key: 'invoiceNumber', label: 'Invoice number', kind: 'text', group: 'Transaction', hint: 'Contains…' },
  { key: 'transactionCode', label: 'Transaction code', kind: 'text', group: 'Transaction', hint: 'Contains…' },
  { key: 'amount', label: 'Amount (exact)', kind: 'amount', group: 'Transaction', hint: 'e.g. 1500.50' },
  { key: 'merchantNumber', label: 'MID', kind: 'text', group: 'Merchant', hint: 'Contains…' },
  { key: 'terminalNumber', label: 'Terminal number', kind: 'text', group: 'Merchant', hint: 'Contains…' },
  { key: 'merchantName', label: 'Merchant name', kind: 'text', group: 'Merchant', hint: 'Contains…' },
  { key: 'paymentMode', label: 'Payment mode', kind: 'select', group: 'Processing' },
  { key: 'settlementStatus', label: 'Settlement status', kind: 'select', group: 'Processing' },
  { key: 'lifeCycleStatus', label: 'Lifecycle status', kind: 'select', group: 'Processing' },
  { key: 'runNumber', label: 'Run number', kind: 'text', group: 'Processing', hint: 'Contains…' },
  { key: 'inputSourceId', label: 'Input source id', kind: 'text', group: 'Processing', hint: 'Contains…' },
  { key: 'dbOrcrToMerchant', label: 'Credit / debit to merchant', kind: 'select', group: 'Payment' },
  { key: 'paymentReleaseStatusEnum', label: 'Payment release status', kind: 'select', group: 'Payment' },
  { key: 'paymentReleaseDate', label: 'Payment release (exact time)', kind: 'text', group: 'Payment', hint: 'e.g. 2026-12-24T11:00:00' },
  { key: 'utr', label: 'UTR', kind: 'text', group: 'Payment', hint: 'Contains…' },
];
const statusTone = (s?: string) => (s === 'SUCCESS' ? 'txt-good' : s === 'FAILED' ? 'txt-bad' : 'txt-warn');
const money = (m?: Record<string, string>) =>
  !m || Object.keys(m).length === 0 ? '—' : Object.entries(m).map(([c, v]) => `${c} ${groupDigits(v)}`).join(' · ');

/** Columns of the list; only C&S business fields (no customer or card data is ever fetched into the platform). */
const COLUMNS: { key: string; label: string; cls?: string }[] = [
  { key: 'salesDateTime', label: 'Sales time', cls: 'mono' },
  { key: 'platformType', label: 'Platform' },
  { key: 'schemeCode', label: 'Scheme' },
  { key: 'paymentMode', label: 'Payment mode' },
  { key: 'txnStatus', label: 'Status' },
  { key: 'amount', label: 'Amount', cls: 'num' },
  { key: 'accounting', label: 'Accounting' },
  { key: 'rrn', label: 'RRN', cls: 'mono' },
  { key: 'arn', label: 'ARN', cls: 'mono' },
  { key: 'merchantName', label: 'Merchant' },
  { key: 'merchantNumber', label: 'MID', cls: 'mono' },
  { key: 'terminalNumber', label: 'TID', cls: 'mono' },
  { key: 'settlementStatus', label: 'Settlement' },
  { key: 'lifeCycleStatus', label: 'Life cycle' },
];

/** Transactions behind the dashboard counts, opened by clicking a platform, scheme or status. */
export default function CandsTransactions() {
  const [params, setParams] = useSearchParams();
  const navigate = useNavigate();
  const today = istDate(0);
  const from = params.get('from') || today;
  const to = params.get('to') || from;
  const platform = params.get('platform') || '';
  const scheme = params.get('scheme') || '';
  const group = params.get('group') || '';
  const status = params.get('status') || '';
  const q = params.get('q') || '';
  const acc = params.get('accounting') || '';
  const page = Number(params.get('page') || 0);
  const fieldValues = Object.fromEntries(FIELD_FILTERS.map((f) => [f.key, params.get(f.key) || '']));
  const activeFields = FIELD_FILTERS.filter((f) => fieldValues[f.key]);
  const [drawer, setDrawer] = useState(false);
  const sizeParam = Number(params.get('size'));
  const size = PAGE_SIZES.includes(sizeParam) ? sizeParam : DEFAULT_SIZE;
  const [data, setData] = useState<Page | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [text, setText] = useState(q);
  const timer = useRef<ReturnType<typeof setTimeout>>();

  const set = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(changes).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
    if (!('page' in changes)) next.delete('page');
    setParams(next);
  };

  const load = () => {
    clearTimeout(timer.current);
    get<Page>(`/api/cands-api/transactions${qs({ from, to, platform, scheme, group, status, q, accounting: acc, ...fieldValues, page: String(page), size: String(size) })}`)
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

  const s = data?.summary;
  const pages = data ? Math.max(1, Math.ceil(data.total / size)) : 1;
  const filters = [platform && `platform ${platform}`, group && `scheme ${group}`, scheme && `code ${scheme}`, status && `status ${status}`, acc && (acc === 'IN' ? 'in accounting' : 'not in accounting'), ...activeFields.map((f) => `${f.label} ${fieldValues[f.key]}`)].filter(Boolean);
  const pager = data && data.total > 0 ? (
    <Paginator
      page={Math.min(page, pages - 1)}
      pages={pages}
      size={size}
      total={data.total}
      onPage={(p) => set({ page: p > 0 ? String(p) : '', size: params.get('size') || '' })}
      onSize={(n) => set({ size: n === DEFAULT_SIZE ? '' : String(n) })}
    />
  ) : null;
  return (
    <>
      <div className="topbar">
        <div>
          <Link to={tabHome().to} className="muted">← {tabHome().label}</Link>
          <h1>
            C&amp;S transactions{platform ? ` – ${platform}` : ''}{group ? ` – ${group}` : ''}{status ? ` – ${status}` : ''}{acc === 'NOT_IN' ? ' – not in accounting' : acc === 'IN' ? ' – in accounting' : ''}
            {data?.environment && <span className="env-chip" style={{ marginLeft: 8 }}>{data.environment}</span>}
            {data?.live && <span className="live-pill live"><i />Live</span>}
          </h1>
          <p className="muted" style={{ margin: '4px 0 0' }}>
            {from === to ? from : `${from} → ${to}`} · read live from the C&amp;S application
            {data?.finishedAt && ` · fetched ${fmtTime(data.finishedAt)}`}
          </p>
        </div>
      </div>

      <Card
        title={data ? `${groupDigits(data.total)} transaction${data.total === 1 ? '' : 's'}` : 'Transactions'}
        sub={filters.length ? filters.join(' · ') : 'all platforms, schemes and statuses'}
        actions={
          <span className="filters" style={{ margin: 0, alignItems: 'flex-end', flexWrap: 'wrap' }}>
            <label>From<input type="date" value={from} max={to} onChange={(e) => set({ from: e.target.value })} /></label>
            <label>To<input type="date" value={to} min={from} max={today} onChange={(e) => set({ to: e.target.value })} /></label>
            <label>Platform
              <select value={platform} onChange={(e) => set({ platform: e.target.value })}>
                <option value="">All</option>
                {(data?.platforms ?? []).map((p) => <option key={p}>{p}</option>)}
              </select>
            </label>
            <label>Scheme
              <select value={group} onChange={(e) => set({ group: e.target.value, scheme: '' })}>
                <option value="">All</option>
                {(data?.groups ?? []).concat('Not grouped').map((g) => <option key={g}>{g}</option>)}
              </select>
            </label>
            <label>Scheme code
              <select value={scheme} onChange={(e) => set({ scheme: e.target.value })}>
                <option value="">All</option>
                {(data?.schemes ?? []).map((p) => <option key={p}>{p}</option>)}
              </select>
            </label>
            <label>Status
              <select value={status} onChange={(e) => set({ status: e.target.value })}>
                <option value="">All</option>
                {(data?.statuses ?? []).map((p) => <option key={p} value={p}>{p === '(missing)' ? 'no status' : p}</option>)}
              </select>
            </label>
            <label>Accounting
              <select value={acc} onChange={(e) => set({ accounting: e.target.value })}>
                <option value="">All</option>
                <option value="IN">In accounting</option>
                <option value="NOT_IN">Not in accounting</option>
              </select>
            </label>
            <form onSubmit={(e) => { e.preventDefault(); set({ q: text }); }} style={{ display: 'contents' }}>
              <label>Search<input placeholder="id, RRN, merchant…" value={text} onChange={(e) => setText(e.target.value)} /></label>
            </form>
            <button type="button" className="btn-filter" onClick={() => setDrawer(true)}>
              Filters{activeFields.length > 0 && <span className="badge-count">{activeFields.length}</span>}
            </button>
            {(filters.length > 0 || q) && <button className="link" onClick={() => { setText(''); setParams(new URLSearchParams({ from, to })); }}>Clear filters</button>}
          </span>
        }
      >
        <ErrorBox error={error} />
        {data?.state === 'NOT_CONFIGURED' && <p className="muted">{data.message}</p>}
        {data?.state === 'LOADING' && data.rows.length === 0 && <div className="loading-bar"><i /></div>}
        {s && (
          <div className="chips" style={{ marginBottom: 10 }}>
            <span className="chip ok">Approved {groupDigits(s.success)} · {money(s.successAmount)}</span>
            <span className="chip bad">Failed {groupDigits(s.failed)} · {money(s.failedAmount)}</span>
            {s.other > 0 && <span className="chip">Other {groupDigits(s.other)}</span>}
            {s.inAccounting != null && <span className="chip ok">In accounting {groupDigits(s.inAccounting)}</span>}
            {s.notInAccounting != null && <span className="chip acc">Not in accounting {groupDigits(s.notInAccounting)}</span>}
          </div>
        )}
        {data && data.state === 'READY' && data.total === 0 && <p className="muted">No transactions match these filters.</p>}
        {data && data.rows.length > 0 && pager}
        {data && data.rows.length > 0 && (
          <div style={{ overflow: 'auto' }}>
            <table className="count-table txn-list">
              <thead>
                <tr>{COLUMNS.map((c) => <th key={c.key} className={c.cls === 'num' ? 'num' : ''}>{c.label}</th>)}<th aria-label="Open" /></tr>
              </thead>
              <tbody>
                {data.rows.map((t, i) => (
                  <tr key={(t.id ?? '') + i} className={'txn-click' + (t.txnStatus === 'FAILED' ? ' failed' : '')} title={t.id ? 'Open transaction details' : undefined}
                    onClick={(e) => { if (t.id && !(e.target as HTMLElement).closest('a,button')) navigate(txnUrl(t.id, from, to)); }}>
                    {COLUMNS.map((c) => (
                      <td key={c.key} className={c.cls ?? ''} style={{ whiteSpace: c.key === 'accounting' ? 'normal' : 'nowrap', minWidth: c.key === 'accounting' ? 220 : undefined }}>
                        <Cell col={c.key} t={t} onPick={set} from={from} to={to} />
                      </td>
                    ))}
                    <td>{t.id && <Link className="go-btn" to={txnUrl(t.id, from, to)} title="Transaction details and life cycle" aria-label="Open transaction">›</Link>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {data && data.total > 0 && pager}
      </Card>
      {drawer && (
        <FilterDrawer
          values={fieldValues}
          platforms={data?.platforms ?? []}
          statuses={data?.statuses ?? []}
          schemes={data?.schemes ?? []}
          platform={platform}
          status={status}
          scheme={scheme}
          from={from}
          to={to}
          today={today}
          options={data?.fieldOptions ?? {}}
          onClose={() => setDrawer(false)}
          onApply={(v) => { set(v); setDrawer(false); }}
        />
      )}
    </>
  );
}

function FilterDrawer({ values, platforms, statuses, schemes, platform, status, scheme, from, to, today, options, onClose, onApply }: {
  values: Record<string, string>; platforms: string[]; statuses: string[]; schemes: string[];
  platform: string; status: string; scheme: string; from: string; to: string; today: string;
  options: Record<string, string[]>; onClose: () => void; onApply: (v: Record<string, string>) => void;
}) {
  const [draft, setDraft] = useState<Record<string, string>>({ ...values, platform, status, scheme, from, to });
  const put = (k: string, v: string) => setDraft((d) => ({ ...d, [k]: v }));
  useEffect(() => {
    const esc = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', esc);
    return () => window.removeEventListener('keydown', esc);
  }, []);
  const reset = () => setDraft({ ...Object.fromEntries(Object.keys(draft).map((k) => [k, ''])), from, to });
  return (
    <div className="fdrawer-back" onClick={onClose}>
      <form className="fdrawer" role="dialog" aria-label="Filter by" onClick={(e) => e.stopPropagation()}
        onSubmit={(e) => { e.preventDefault(); onApply(Object.fromEntries(Object.entries(draft).map(([k, v]) => [k, v.trim() || (k === 'from' ? from : k === 'to' ? to : '')]))); }}>
        <div className="fdrawer-head">
          <div><h3>Filters</h3><p className="muted">Narrow the C&amp;S transactions for this date range</p></div>
          <button type="button" className="fdrawer-x" aria-label="Close" onClick={onClose}>×</button>
        </div>
        <div className="fdrawer-body">
          {GROUPS.map((g) => (
            <fieldset key={g} className="fgroup">
              <legend>{g}</legend>
              {g === 'Transaction' && (
                <>
                  <div className="ff"><span>Transaction date range</span>
                    <div className="ff-range">
                      <input type="date" aria-label="From date" value={draft.from} max={draft.to || today} onChange={(e) => put('from', e.target.value)} />
                      <span className="muted">to</span>
                      <input type="date" aria-label="To date" value={draft.to} min={draft.from} max={today} onChange={(e) => put('to', e.target.value)} />
                    </div>
                  </div>
                  <label className="ff"><span>Platform type</span>
                    <select value={draft.platform} onChange={(e) => put('platform', e.target.value)}>
                      <option value="">All platforms</option>
                      {platforms.map((p) => <option key={p}>{p}</option>)}
                    </select>
                  </label>
                  <label className="ff"><span>Transaction status</span>
                    <select value={draft.status} onChange={(e) => put('status', e.target.value)}>
                      <option value="">All statuses</option>
                      {statuses.map((p) => <option key={p} value={p}>{p === '(missing)' ? 'no status' : p}</option>)}
                    </select>
                  </label>
                  <label className="ff"><span>Scheme code</span>
                    <select value={draft.scheme} onChange={(e) => put('scheme', e.target.value)}>
                      <option value="">All scheme codes</option>
                      {schemes.map((p) => <option key={p}>{p}</option>)}
                    </select>
                  </label>
                </>
              )}
              {FIELD_FILTERS.filter((f) => f.group === g).map((f) => (
                <label key={f.key} className="ff"><span>{f.label}</span>
                  {f.kind === 'select' ? (
                    <select value={draft[f.key]} onChange={(e) => put(f.key, e.target.value)}>
                      <option value="">Any</option>
                      {(options[f.key] ?? []).map((o) => <option key={o}>{o}</option>)}
                    </select>
                  ) : (
                    <input value={draft[f.key]} placeholder={f.hint}
                      inputMode={f.kind === 'amount' ? 'decimal' : undefined}
                      pattern={f.kind === 'amount' ? '[0-9]+([.][0-9]{1,2})?' : undefined}
                      title={f.kind === 'amount' ? 'Exact amount, e.g. 1500 or 1500.50' : undefined}
                      onChange={(e) => put(f.key, e.target.value)} />
                  )}
                </label>
              ))}
            </fieldset>
          ))}
          <p className="muted fdrawer-note">Card number and card BIN are not filterable – the platform never stores card data.</p>
        </div>
        <div className="fdrawer-foot">
          <button type="button" className="link" onClick={reset}>Clear all</button>
          <button type="submit" className="primary">Apply filters</button>
        </div>
      </form>
    </div>
  );
}

export const txnUrl = (id: string, from: string, to: string) => `${txnBase()}/view?${new URLSearchParams({ id, from, to })}`;

function Cell({ col, t, onPick, from, to }: { col: string; t: Txn; onPick: (c: Record<string, string>) => void; from: string; to: string }) {
  const v = t[col];
  if (col === 'id' && v) return <Link to={txnUrl(v, from, to)}>{v}</Link>;
  if (col === 'accounting') {
    return (
      <>
        <AccountingBadge mark={v} entries={t.accountingEntries} />
        <AccountingEntries entries={t.accountingEntries} />
      </>
    );
  }
  if (col === 'amount') return <>{v ? `${t.currency} ${groupDigits(v)}` : '—'}</>;
  if (col === 'salesDateTime') return <>{(v ?? '').replace('T', ' ').slice(0, 19) || '—'}</>;
  if (col === 'txnStatus') return <b className={statusTone(v)}>{!v || v === '(missing)' ? 'no status' : v}</b>;
  if ((col === 'platformType' || col === 'schemeCode') && v) {
    return <button className="link" onClick={() => onPick(col === 'platformType' ? { platform: v } : { scheme: v, group: '' })}>{v}</button>;
  }
  return <>{v || '—'}</>;
}

function Paginator({ page, pages, size, total, onPage, onSize }: {
  page: number; pages: number; size: number; total: number;
  onPage: (p: number) => void; onSize: (n: number) => void;
}) {
  const first = page * size + 1;
  const last = Math.min(total, (page + 1) * size);
  return (
    <div className="mpager">
      <label className="mpager-size">
        Items per page:
        <select value={size} onChange={(e) => onSize(Number(e.target.value))}>
          {PAGE_SIZES.map((n) => <option key={n} value={n}>{n}</option>)}
        </select>
      </label>
      <span className="mpager-range">{groupDigits(first)} – {groupDigits(last)} of {groupDigits(total)}</span>
      <span className="mpager-nav">
        <button type="button" title="First page" aria-label="First page" disabled={page === 0} onClick={() => onPage(0)}>|‹</button>
        <button type="button" title="Previous page" aria-label="Previous page" disabled={page === 0} onClick={() => onPage(page - 1)}>‹</button>
        <button type="button" title="Next page" aria-label="Next page" disabled={page + 1 >= pages} onClick={() => onPage(page + 1)}>›</button>
        <button type="button" title="Last page" aria-label="Last page" disabled={page + 1 >= pages} onClick={() => onPage(pages - 1)}>›|</button>
      </span>
    </div>
  );
}

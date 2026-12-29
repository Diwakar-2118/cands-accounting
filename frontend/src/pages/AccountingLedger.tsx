import { Fragment, useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { ErrorBox } from '../components';
import { fmtTime, groupDigits, istDate } from '../format';
import { listUrl, RANGES, useCandsSummary } from './CandsLive';

type Totals = { debitCount: number; debit: string; creditCount: number; credit: string; net: string };
type LedgerRow = {
  postedAt: string | null;
  description: string | null;
  side: string | null;
  debit: string | null;
  credit: string | null;
  balance: string;
  currency: string | null;
  rrn: string | null;
  line: string | null;
  collection: string;
  cands: 'IN' | 'NOT_IN' | 'CHECKING' | 'UNKNOWN';
  ttCode?: string;
  ruleId?: string;
  expectedLedger?: string | null;
  ruleCheck?: 'OK' | 'WRONG_SIDE' | 'RULE_INCOMPLETE';
  candsTxn?: { id: string; platformType: string; schemeCode: string; txnStatus: string; salesDateTime: string; merchantName: string; amount: string };
};
type Ledger = {
  state: 'LOADING' | 'READY' | 'ERROR' | 'UNAVAILABLE';
  message?: string;
  error?: string | null;
  database?: string;
  finishedAt?: string | null;
  collectionsScanned?: number;
  ms?: number;
  candsState?: 'LOADING' | 'READY' | 'UNAVAILABLE';
  candsMessage?: string;
  total?: number;
  page?: number;
  size?: number;
  rows?: LedgerRow[];
  totals?: Totals;
  closingBalance?: string;
  byDescription?: (Totals & { description: string })[];
  entriesInRange?: number;
  notInCands?: number | null;
  descriptions?: string[];
  collections?: string[];
  lines?: string[];
  postingRules?: PostingPlatform[];
  withoutRule?: (Totals & { description: string })[];
  rulesFor?: string | null;
  rulesForPlatforms?: string[];
};
type PostingRule = {
  id: string; ttCode: string; module?: string | null; posted?: string[]; category: string; debitLedger: string; creditLedger: string; group: string; flag?: string | null;
  debitCount: number; debit: string; creditCount: number; credit: string; wrongSide: number; groupDifference?: string;
  status: 'NOT_POSTED' | 'BALANCED' | 'UNBALANCED' | 'WRONG_SIDE' | 'RULE_INCOMPLETE' | 'POSTED';
};
type PostingPlatform = { code: string; name: string; candsPlatform: string; source: string; rules: PostingRule[] };
const RULE_STATUS: Record<PostingRule['status'], [string, string, string]> = {
  BALANCED: ['good', 'Balanced', 'Debits equal credits for this entry (with its one-legged parts)'],
  UNBALANCED: ['bad', 'Unbalanced', 'Debits and credits of this entry group differ in these dates'],
  WRONG_SIDE: ['bad', 'Wrong side', 'Posted on a side the rule has no ledger for'],
  RULE_INCOMPLETE: ['warn', 'Rule incomplete', 'The supplied table misses a ledger for this category'],
  NOT_POSTED: ['muted', 'Not posted', 'No entry of this category in these dates'],
  POSTED: ['good', 'Posted', 'One-legged entry; the table gives no other leg to balance it against'],
};

const PAGE = 200;
const num = (v?: string | null) => (v == null || v === '' ? '' : groupDigits(Number(v).toFixed(2)));
const istDateTime = (iso: string | null) =>
  iso ? new Date(iso).toLocaleString('en-GB', { timeZone: 'Asia/Kolkata', day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }).replace(',', '') : '';

/** Accounting validation as a general ledger: entries posted in the dates, debit / credit / balance, checked against C&S. */
export default function AccountingLedger() {
  const [params, setParams] = useSearchParams();
  const today = istDate(0);
  const p = (k: string, d = '') => params.get(k) ?? d;
  const from = p('from', today);
  const to = p('to', today);
  const page = Number(p('page', '0')) || 0;
  const set = (patch: Record<string, string | undefined>) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
    if (!('page' in patch)) next.delete('page');
    setParams(next, { replace: true });
  };
  const [q, setQ] = useState(p('q'));
  const [showCands, setShowCands] = useState(true);
  const [groupByDesc, setGroupByDesc] = useState(false);
  const [data, setData] = useState<Ledger | null>(null);
  const [error, setError] = useState<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>();
  const cands = useCandsSummary(from, to);

  const filters = { from, to, q: p('q') || undefined, description: p('description') || undefined, side: p('side') || undefined,
    line: p('line') || undefined, collection: p('collection') || undefined, cands: p('cands') || undefined, tt: p('tt') || undefined };
  const load = (refresh = false) => {
    clearTimeout(timer.current);
    setError(null);
    get<Ledger>(`/api/accounting/ledger${qs({ ...filters, refresh: refresh ? 'true' : undefined, page, size: PAGE })}`)
      .then((d) => {
        setData(d);
        if (d.state === 'LOADING' || d.candsState === 'LOADING') timer.current = setTimeout(() => load(), 3000);
      })
      .catch((e) => setError((e as Error).message));
  };
  useEffect(() => {
    load();
    return () => clearTimeout(timer.current);
  }, [params.toString()]);
  useEffect(() => {
    const t = setTimeout(() => q !== p('q') && set({ q: q || undefined }), 400);
    return () => clearTimeout(t);
  }, [q]);

  const exportCsv = async () => {
    const all = await get<Ledger>(`/api/accounting/ledger${qs({ ...filters, page: 0, size: 1000 })}`);
    const head = ['Posting date (IST)', 'Account / description', 'Side', 'Debit', 'Credit', 'Balance', 'Currency', 'RRN', 'Line', 'Collection', 'C&S check', 'C&S transaction', 'Platform', 'C&S status'];
    const esc = (v: unknown) => `"${String(v ?? '').replace(/"/g, '""')}"`;
    const lines = (all.rows ?? []).map((r) => [istDateTime(r.postedAt), r.description, r.side, r.debit, r.credit, r.balance, r.currency, r.rrn, r.line, r.collection, r.cands,
      r.candsTxn?.id, r.candsTxn?.platformType, r.candsTxn?.txnStatus].map(esc).join(','));
    const blob = new Blob([[head.map(esc).join(','), ...lines].join('\r\n')], { type: 'text/csv' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = `accounting-ledger-${from}${from === to ? '' : `_${to}`}.csv`;
    a.click();
    URL.revokeObjectURL(a.href);
  };

  const t = data?.totals;
  const acc = cands.data?.result?.accounting;
  const rows = data?.rows ?? [];
  const pages = data?.total ? Math.ceil(data.total / PAGE) : 1;
  const cur = rows.find((r) => r.currency)?.currency ?? 'INR';

  return (
    <>
      <div className="gl-top">
        <div>
          <div className="gl-crumb"><Link to="/">Dashboard</Link> › Accounting</div>
          <h1>General Ledger</h1>
        </div>
        <span className="gl-actions">
          <span className="seg-toggle" role="group" aria-label="Range">
            {RANGES.map((x) => {
              const [f, tt] = x.range();
              return <button key={x.label} className={f === from && tt === to ? 'on' : ''} onClick={() => set({ from: f, to: tt })}>{x.label}</button>;
            })}
          </span>
          <button onClick={exportCsv} disabled={!rows.length}>⬇ Export CSV</button>
          <button onClick={() => load(true)} disabled={data?.state === 'LOADING'} title="Read the accounting entries again">↻</button>
        </span>
      </div>

      <div className="gl-filters">
        <label>From<input type="date" value={from} max={to} onChange={(e) => set({ from: e.target.value })} /></label>
        <label>To<input type="date" value={to} min={from} max={today} onChange={(e) => set({ to: e.target.value })} /></label>
        <label>Account (description)
          <select value={p('description')} onChange={(e) => set({ description: e.target.value || undefined })}>
            <option value="">All</option>{data?.descriptions?.map((d) => <option key={d}>{d}</option>)}
          </select>
        </label>
        <label>Voucher no (RRN) / C&amp;S txn id<input value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search…" /></label>
        <label>Debit / Credit
          <select value={p('side')} onChange={(e) => set({ side: e.target.value || undefined })}>
            <option value="">All</option><option value="DEBIT">Debit</option><option value="CREDIT">Credit</option>
          </select>
        </label>
        <label>Line
          <select value={p('line')} onChange={(e) => set({ line: e.target.value || undefined })}>
            <option value="">All</option>{data?.lines?.map((d) => <option key={d}>{d}</option>)}
          </select>
        </label>
        <label>Collection
          <select value={p('collection')} onChange={(e) => set({ collection: e.target.value || undefined })}>
            <option value="">All</option>{data?.collections?.map((d) => <option key={d}>{d}</option>)}
          </select>
        </label>
        <label>C&amp;S check
          <select value={p('cands')} onChange={(e) => set({ cands: e.target.value || undefined })}>
            <option value="">All</option><option value="IN">Found in C&amp;S</option><option value="NOT_IN">Not in C&amp;S</option>
          </select>
        </label>
        <label>Posting rule
          <select value={p('tt')} onChange={(e) => set({ tt: e.target.value || undefined })}>
            <option value="">All</option>
            {data?.postingRules?.map((pl) => (
              <optgroup key={pl.code} label={`${pl.code} – ${pl.name}`}>
                <option value={pl.code}>All {pl.name} entries</option>
                {pl.rules.map((r) => <option key={r.id} value={r.id}>{r.ttCode} · {r.category}</option>)}
              </optgroup>
            ))}
            <optgroup label="Checks">
              <option value="WRONG_SIDE">Posted on the wrong side</option>
              <option value="NO_RULE">No posting rule</option>
            </optgroup>
          </select>
        </label>
        <label className="gl-check"><input type="checkbox" checked={showCands} onChange={(e) => setShowCands(e.target.checked)} />Show C&amp;S transaction columns</label>
        <label className="gl-check"><input type="checkbox" checked={groupByDesc} onChange={(e) => setGroupByDesc(e.target.checked)} />Group by account (description)</label>
      </div>

      <ErrorBox error={error || data?.error || (data?.state === 'UNAVAILABLE' ? data.message ?? null : null)} />
      {data?.candsState === 'UNAVAILABLE' && <div className="banner">{data.candsMessage} – the accounting entries below are still shown; the C&amp;S check resumes when the C&amp;S API answers again.</div>}
      {data?.state === 'READY' && data.ms != null && data.ms > 20000 && <p className="muted" style={{ fontSize: 12, margin: '-6px 0 10px' }}>Reading the entries took {(data.ms / 1000).toFixed(0)} s (posting time is not indexed in the accounting database); the result is kept for 3 minutes.</p>}

      <div className="gl-kpis">
        <div><span>Entries</span><b>{groupDigits(data?.total ?? 0)}</b><small>{groupDigits(data?.entriesInRange ?? 0)} posted in the dates</small></div>
        <div><span>Debit ({cur})</span><b>{num(t?.debit) || '0.00'}</b><small>{groupDigits(t?.debitCount ?? 0)} entries</small></div>
        <div><span>Credit ({cur})</span><b>{num(t?.credit) || '0.00'}</b><small>{groupDigits(t?.creditCount ?? 0)} entries</small></div>
        <div><span>Net (debit − credit)</span><b>{num(t?.net) || '0.00'}</b><small>over the rows shown</small></div>
        <div className={data?.notInCands ? 'acc' : ''}>
          <span>Entries not in C&amp;S</span>
          <b>{data?.notInCands == null ? (data?.candsState === 'UNAVAILABLE' ? '—' : '…') : groupDigits(data.notInCands)}</b>
          <small>{data?.notInCands ? <button className="link" onClick={() => set({ cands: 'NOT_IN' })}>show them</button> : data?.candsState === 'READY' ? 'every RRN found in C&S' : 'C&S not available'}</small>
        </div>
        <div className={acc?.notIn ? 'acc' : ''}>
          <span>C&amp;S txns not in accounting</span>
          <b>{acc?.state === 'READY' ? groupDigits(acc.notIn ?? 0) : cands.data?.state === 'ERROR' ? '—' : '…'}</b>
          <small>{acc?.notIn ? <Link to={listUrl(from, to, { accounting: 'NOT_IN' })}>show them</Link> : acc?.state === 'READY' ? 'every C&S txn posted' : 'C&S not available'}</small>
        </div>
      </div>

      {data?.postingRules && data.postingRules.length > 0 && (
        <PostingRulesPanel key={data.rulesFor ?? ''} platforms={data.postingRules} withoutRule={data.withoutRule ?? []} active={p('tt')} onPick={(tt) => set({ tt })}
          focus={data.rulesFor ?? null} focusPlatforms={data.rulesForPlatforms ?? []}
          onDescription={(d) => set({ description: d, tt: undefined })} />
      )}

      <div className="gl-table-wrap">
        {data?.state === 'LOADING' && !rows.length && <div className="loading-bar"><i /></div>}
        <table className="gl-table">
          <thead>
            <tr>
              <th style={{ width: 44 }} />
              <th>Posting date</th>
              <th>Account (description)</th>
              <th className="num">Debit ({cur})</th>
              <th className="num">Credit ({cur})</th>
              <th className="num">Balance ({cur})</th>
              <th>TT code</th>
              <th>Ledger (as per rule)</th>
              <th>Voucher type (line)</th>
              <th>Voucher no (RRN)</th>
              {showCands && <th>Against (C&amp;S transaction)</th>}
              <th>C&amp;S check</th>
              <th>Collection</th>
            </tr>
          </thead>
          <tbody>
            {groupByDesc ? (
              (data?.byDescription ?? []).map((d, i) => (
                <Fragment key={d.description}>
                  <tr className="clickable" onClick={() => { setGroupByDesc(false); set({ description: d.description }); }}>
                    <td className="gl-n">{i + 1}</td>
                    <td />
                    <td><b>{d.description}</b> <span className="muted">· {d.debitCount} DR / {d.creditCount} CR</span></td>
                    <td className="num">{num(d.debit)}</td>
                    <td className="num">{num(d.credit)}</td>
                    <td className="num">{num(d.net)}</td>
                    <td colSpan={showCands ? 7 : 6} className="muted">click to open the entries</td>
                  </tr>
                </Fragment>
              ))
            ) : rows.map((r, i) => (
              <tr key={i} className={r.cands === 'NOT_IN' ? 'gl-flag' : ''}>
                <td className="gl-n">{page * PAGE + i + 1}</td>
                <td style={{ whiteSpace: 'nowrap' }}>{istDateTime(r.postedAt)}</td>
                <td>{r.description}</td>
                <td className="num">{num(r.debit)}</td>
                <td className="num">{num(r.credit)}</td>
                <td className="num">{num(r.balance)}</td>
                <td>{r.ttCode ? <button className="link mono" onClick={() => set({ tt: r.ruleId ?? r.ttCode })}>{r.ttCode}</button> : <span className="muted">—</span>}</td>
                <td className="gl-ledger">
                  {r.ruleCheck === 'WRONG_SIDE' ? <span className="badge bad" title="The posting rule has no ledger on this side">✗ {r.side?.toLowerCase()} not expected</span>
                    : r.ruleCheck === 'RULE_INCOMPLETE' ? <span className="badge warn" title="Ledger missing in the supplied table">ledger not supplied</span>
                      : r.expectedLedger ?? ''}
                </td>
                <td>{r.line}</td>
                <td className="mono">{r.rrn}</td>
                {showCands && (
                  <td>
                    {r.candsTxn ? (
                      <Link to={listUrl(from, to, { q: r.candsTxn.id })} title={`${r.candsTxn.merchantName} · ${r.candsTxn.salesDateTime}`}>
                        <span className="mono">{r.candsTxn.id}</span> <span className="muted">· {r.candsTxn.platformType} {r.candsTxn.schemeCode} · {r.candsTxn.txnStatus || 'no status'}</span>
                      </Link>
                    ) : <span className="muted">—</span>}
                  </td>
                )}
                <td>
                  {r.cands === 'IN' ? <span className="badge good">✓ In C&amp;S</span>
                    : r.cands === 'NOT_IN' ? <span className="badge acc" title="No C&S transaction of these dates has this RRN">Not in C&amp;S</span>
                      : r.cands === 'UNKNOWN' ? <span className="badge muted" title={data?.candsMessage}>Not checked</span>
                        : <span className="badge muted">Checking…</span>}
                </td>
                <td className="mono muted">{r.collection}</td>
              </tr>
            ))}
            {data?.state === 'READY' && !groupByDesc && rows.length === 0 && (
              <tr><td colSpan={13} className="muted" style={{ textAlign: 'center', padding: 24 }}>No accounting entries for these filters.</td></tr>
            )}
          </tbody>
          {t && (rows.length > 0 || groupByDesc) && (
            <tfoot>
              <tr>
                <td />
                <td />
                <td><b>Total</b></td>
                <td className="num"><b>{num(t.debit)}</b></td>
                <td className="num"><b>{num(t.credit)}</b></td>
                <td className="num"><b>{num(data?.closingBalance)}</b></td>
                <td colSpan={showCands ? 7 : 6} />
              </tr>
            </tfoot>
          )}
        </table>
      </div>
      <div className="gl-foot">
        <span>
          Read-only from <span className="mono">{data?.database ?? 'touaccounting'}</span> ({data?.collectionsScanned ?? 0} entry collections
          {data?.ms ? ` · ${(data.ms / 1000).toFixed(1)} s` : ''}{data?.finishedAt ? ` · read ${fmtTime(data.finishedAt)}` : ''}). Opening balances are not read, so Balance is the running net of the rows shown.
          RRN = accounting entry ae001 = C&amp;S rrn.
        </span>
        {pages > 1 && (
          <span className="pager">
            <button disabled={page === 0} onClick={() => set({ page: String(page - 1) })}>‹</button>
            page {page + 1} of {pages}
            <button disabled={page + 1 >= pages} onClick={() => set({ page: String(page + 1) })}>›</button>
          </span>
        )}
      </div>
    </>
  );
}

/** Posting rules per platform with what was actually posted in the dates; a row click filters the ledger. */
function PostingRulesPanel({ platforms: allPlatforms, withoutRule, active, onPick, onDescription, focus, focusPlatforms }: {
  platforms: PostingPlatform[]; withoutRule: (Totals & { description: string })[]; active: string;
  onPick: (tt: string | undefined) => void; onDescription: (d: string) => void;
  focus: string | null; focusPlatforms: string[];
}) {
  // With an RRN / txn id searched: only the rule sets and TT codes that transaction posted.
  const platforms = focus
    ? allPlatforms.map((x) => ({ ...x, rules: x.rules.filter((r) => r.status !== 'NOT_POSTED') })).filter((x) => x.rules.length > 0)
    : allPlatforms;
  if (focus && platforms.length === 0 && withoutRule.length === 0) {
    return (
      <section className="pr-card">
        <header className="pr-head"><span className="pr-toggle">Posting rules (TT codes)</span>
          <span className="muted pr-sub">No accounting entries for “{focus}” in these dates.</span></header>
      </section>
    );
  }
  if (platforms.length === 0) return (
    <section className="pr-card"><header className="pr-head"><span className="pr-toggle">Posting rules (TT codes)</span></header>
      <PostingRulesNoTt withoutRule={withoutRule} onDescription={onDescription} /></section>
  );
  return <PostingRulesTabs platforms={platforms} withoutRule={withoutRule} active={active} onPick={onPick} onDescription={onDescription}
    focus={focus} focusPlatforms={focusPlatforms} />;
}

function PostingRulesNoTt({ withoutRule, onDescription }: { withoutRule: (Totals & { description: string })[]; onDescription: (d: string) => void }) {
  return (
    <div className="pr-wrap">
      <table className="pr-table">
        <thead><tr><th>Entry description (as posted)</th><th className="num">Debit</th><th className="num">Credit</th><th>Check</th></tr></thead>
        <tbody>
          {withoutRule.map((d) => (
            <tr key={d.description} onClick={() => onDescription(d.description)} title="Show these entries in the ledger below">
              <td>{d.description}</td>
              <td className="num">{d.debitCount ? <>{num(d.debit)}<small> · {d.debitCount}</small></> : ''}</td>
              <td className="num">{d.creditCount ? <>{num(d.credit)}<small> · {d.creditCount}</small></> : ''}</td>
              <td><span className="badge warn">Not in the TT-code tables</span></td>
            </tr>
          ))}
        </tbody>
      </table>
      <p className="muted pr-note">These descriptions were posted but are not a category in any supplied TT-code table. Send their TT code and ledgers to have them checked.</p>
    </div>
  );
}

function PostingRulesTabs({ platforms, withoutRule, active, onPick, onDescription, focus, focusPlatforms }: {
  platforms: PostingPlatform[]; withoutRule: (Totals & { description: string })[]; active: string;
  onPick: (tt: string | undefined) => void; onDescription: (d: string) => void;
  focus: string | null; focusPlatforms: string[];
}) {
  const [open, setOpen] = useState(true);
  const [tab, setTab] = useState((platforms.find((x) => x.code === 'SP') ?? platforms[0]).code);
  const pl = platforms.find((x) => x.code === tab) ?? platforms[0];
  const [q, setQ] = useState('');
  const needle = q.trim().toLowerCase();
  const shown = pl.rules.filter((r) => !needle || [r.ttCode, r.category, r.module, r.debitLedger, r.creditLedger, ...(r.posted ?? [])]
    .some((v) => (v ?? '').toLowerCase().includes(needle)));
  const issues = (x: PostingPlatform) => x.rules.filter((r) => r.status === 'UNBALANCED' || r.status === 'WRONG_SIDE').length;
  const posted = pl.rules.filter((r) => r.status !== 'NOT_POSTED').length;
  return (
    <section className="pr-card">
      <header className="pr-head">
        <button type="button" className="pr-toggle" onClick={() => setOpen(!open)} aria-expanded={open}>{open ? '▾' : '▸'} Posting rules (TT codes)</button>
        <nav className="pr-tabs">
          {platforms.map((x) => (
            <button key={x.code} type="button" className={x.code === pl.code ? 'on' : ''} onClick={() => { setTab(x.code); setOpen(true); }}>
              {x.name}{issues(x) > 0 && <span className="badge-count">{issues(x)}</span>}
            </button>
          ))}
          {withoutRule.length > 0 && (
            <button type="button" className={tab === 'NONE' ? 'on' : ''} onClick={() => { setTab('NONE'); setOpen(true); }}>
              No TT code<span className="badge-count">{withoutRule.length}</span>
            </button>
          )}
        </nav>
        {focus
          ? <span className="pr-focus">RRN <b className="mono">{focus}</b>{focusPlatforms.length > 0 && <> · processor <b>{focusPlatforms.join(', ')}</b></>}
              <small className="muted"> · only this transaction's TT codes; clear the search to see all</small></span>
          : tab !== 'NONE' && <span className="muted pr-sub">{posted} of {pl.rules.length} TT codes posted in these dates · {pl.source}</span>}
        {open && tab !== 'NONE' && !focus && <input className="pr-search" placeholder="Find TT code, category or ledger…" value={q} onChange={(e) => setQ(e.target.value)} />}
      </header>
      {open && tab === 'NONE' && <PostingRulesNoTt withoutRule={withoutRule} onDescription={onDescription} />}
      {open && tab !== 'NONE' && (
        <div className="pr-wrap">
          <table className="pr-table">
            <thead>
              <tr><th>TT code</th><th>Module</th><th>Category (entry description)</th><th>Debit ledger</th><th>Credit ledger</th>
                <th className="num">Debit</th><th className="num">Credit</th><th>Check</th></tr>
            </thead>
            <tbody>
              {shown.map((r) => {
                const [cls, label, tip] = RULE_STATUS[r.status];
                const child = r.group !== r.ttCode;
                return (
                  <tr key={r.id} className={(active === r.id ? 'on ' : '') + (r.status === 'NOT_POSTED' ? 'idle' : '')}
                    onClick={() => onPick(active === r.id ? undefined : r.id)} title="Show these entries in the ledger below">
                    <td className="mono">{r.ttCode}</td>
                    <td className="muted">{r.module ?? ''}</td>
                    <td>{child && <span className="muted" title={`One-legged; balanced together with ${r.group}`}>↳ </span>}{r.category}
                      {r.posted && r.posted.length > 0 && <div className="muted pr-posted">posted as “{r.posted.join('”, “')}”</div>}
                      {r.flag && <div className="pr-flag">⚑ {r.flag}</div>}</td>
                    <td>{r.debitLedger || <span className="muted">—</span>}</td>
                    <td>{r.creditLedger || <span className="muted">—</span>}</td>
                    <td className="num">{r.debitCount ? <>{num(r.debit)}<small> · {r.debitCount}</small></> : ''}</td>
                    <td className="num">{r.creditCount ? <>{num(r.credit)}<small> · {r.creditCount}</small></> : ''}</td>
                    <td>
                      <span className={`badge ${cls}`} title={tip}>{label}</span>
                      {r.status === 'UNBALANCED' && r.groupDifference && <small className="muted"> diff {num(r.groupDifference)}{child ? ` (group ${r.group})` : ''}</small>}
                      {r.wrongSide > 0 && <small className="muted"> {r.wrongSide} on wrong side</small>}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          <p className="muted pr-note">
            Entries are matched to a rule by their description (= Category type). The accounting entries do not carry the ledger name,
            so the check covers side (debit / credit) and balance per entry group; “↳” rows post one leg and are balanced with the rule above them.
            {pl.candsPlatform && <> C&amp;S platform: {pl.candsPlatform}.</>}
          </p>
        </div>
      )}
    </section>
  );
}

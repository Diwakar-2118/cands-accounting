import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { fmtTime, groupDigits } from '../format';
import { AccountingBadge } from './AccountingBadge';
import { listUrl, Result, Row, Summary } from './CandsLive';

/** Categorical slots, fixed order (validated reference palette); platforms keep their slot by name order. */
const SERIES = ['#2a78d6', '#eb6834', '#1baf7a', '#eda100', '#e87ba4', '#008300', '#6250d6', '#e34948'];
const MAX_SLICES = 6;

const pct = (n: number, d: number) => (d === 0 ? null : (n * 100) / d);
const fmtPct = (v: number | null) => (v == null ? '—' : `${v >= 99.95 || v === 0 ? v.toFixed(0) : v.toFixed(1)}%`);
const label = (k: string) => (k === '(missing)' ? 'no status' : k);

/** Main currency of a set of amounts: INR when present, otherwise the first one. */
function mainAmount(m?: Record<string, string>): [string, number] | null {
  if (!m) return null;
  const keys = Object.keys(m);
  if (keys.length === 0) return null;
  const c = keys.includes('INR') ? 'INR' : keys[0];
  return [c, Number(m[c]) || 0];
}
const amountOf = (m?: Record<string, string>) => mainAmount(m)?.[1] ?? 0;

/** Overview of C&S → accounting reconciliation for the selected dates, from the live summary only. */
export default function ReconOverview({ data }: { data: Summary | null }) {
  const r = data?.result;
  if (!r) return null;
  const pts = r.series?.points ?? [];
  const slotLabel = (k: string) => (r.series?.unit === 'HOUR' ? `${r.from} ${k}` : k);
  const labels = pts.map((p) => slotLabel(p.key));
  const a = r.accounting;
  const accReady = a?.state === 'READY';
  const inAcc = a?.in ?? 0;
  const notIn = a?.notIn ?? 0;
  const checking = a?.checking ?? 0;
  const reconPct = accReady ? pct(inAcc, inAcc + notIn) : null;
  const approved = mainAmount(r.totals.successAmount);
  const others = r.totals.total - r.totals.success - r.totals.failed;
  const range = r.from === r.to ? r.from : `${r.from} → ${r.to}`;
  const per = r.series?.unit === 'HOUR' ? 'per hour' : 'per day';

  return (
    <div className="recon">
      <div className="kpi-row">
        <KpiCard
          title="Reconciliation status"
          value={fmtPct(reconPct)}
          tone={reconPct === 100 ? 'good' : reconPct == null ? 'plain' : 'warn'}
          sub={accReady ? `${groupDigits(inAcc)} of ${groupDigits(inAcc + notIn)} in accounting` : a?.message ?? 'accounting not checked'}
          badge={reconPct === 100 ? '✓' : undefined}
          values={pts.map((p) => p.inAccounting ?? 0)}
          labels={labels}
          unit="in accounting"
          color="var(--good)"
          to={listUrl(r.from, r.to, { accounting: 'IN' })}
        />
        <KpiCard
          title="Total transactions"
          value={groupDigits(r.totals.total)}
          sub={`${groupDigits(r.totals.success)} approved · ${groupDigits(r.totals.failed)} failed · ${groupDigits(others)} other`}
          values={pts.map((p) => p.total)}
          labels={labels}
          unit="transactions"
          color={SERIES[0]}
          to={listUrl(r.from, r.to, {})}
        />
        <KpiCard
          title="Total approved"
          value={approved ? `${approved[0]} ${groupDigits(approved[1].toFixed(2))}` : '—'}
          sub={Object.keys(r.totals.successAmount).length > 1 ? `also ${Object.keys(r.totals.successAmount).filter((c) => c !== approved?.[0]).join(', ')}` : `approved amount · ${range}`}
          values={pts.map((p) => amountOf(p.successAmount))}
          labels={labels}
          unit={approved?.[0] ?? ''}
          color={SERIES[0]}
          to={listUrl(r.from, r.to, { status: 'SUCCESS' })}
        />
        <KpiCard
          title="Not in accounting"
          value={accReady ? groupDigits(notIn) : '—'}
          tone={accReady && notIn > 0 ? 'acc' : 'plain'}
          sub={!accReady ? 'accounting not checked' : notIn > 0 ? 'discrepancies – click to review' : checking ? `${checking} still checking` : 'no discrepancies'}
          values={pts.map((p) => p.notInAccounting ?? 0)}
          labels={labels}
          unit="not in accounting"
          color="var(--acc)"
          to={listUrl(r.from, r.to, { accounting: 'NOT_IN' })}
        />
        <KpiCard
          title="Approval rate"
          value={r.totals.approvalRate ?? '—'}
          sub="approved ÷ all transactions"
          values={pts.map((p) => pct(p.success, p.total) ?? 0)}
          labels={labels}
          unit="%"
          color={SERIES[0]}
          pctValues
        />
      </div>

      <div className="recon-row three">
        <PlatformDonut r={r} />
        <Timeline r={r} finishedAt={data?.finishedAt} />
        <AccountingRing r={r} />
      </div>

      <div className="recon-row two">
        <RecentTable r={r} />
        <PlatformList r={r} />
      </div>
      <p className="muted recon-foot">Trend lines show {per} counts for {range}. Accounting is matched on RRN (C&amp;S rrn = accounting entry ae001), read-only.</p>
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ KPI cards

function KpiCard(p: {
  title: string; value: string; sub: string; values: number[]; labels: string[]; unit: string; color: string;
  tone?: string; badge?: string; to?: string; pctValues?: boolean;
}) {
  const body = (
    <div className={`kcard ${p.tone ?? ''}`}>
      <div className="kcard-head">
        <span>{p.title}</span>
        {p.badge && <span className="kcard-badge">{p.badge}</span>}
      </div>
      <div className="kcard-value">{p.value}</div>
      <div className="kcard-sub" title={p.sub}>{p.sub}</div>
      <Spark values={p.values} labels={p.labels} color={p.color}
        fmt={(v) => (p.pctValues ? `${v.toFixed(1)}%` : `${groupDigits(Number.isInteger(v) ? v : v.toFixed(2))} ${p.unit}`)} />
    </div>
  );
  return p.to ? <Link to={p.to} className="kcard-link">{body}</Link> : body;
}

/** 2px trend line with a soft area and a hover read-out of the slot under the pointer. */
function Spark({ values, labels, color, fmt }: { values: number[]; labels: string[]; color: string; fmt: (v: number) => string }) {
  const [hover, setHover] = useState<number | null>(null);
  if (values.length < 2) return <div className="spark" />;
  const W = 200;
  const H = 40;
  const max = Math.max(...values, 1);
  const x = (i: number) => (i * W) / (values.length - 1);
  const y = (v: number) => H - 2 - (v / max) * (H - 6);
  const line = values.map((v, i) => `${x(i).toFixed(1)},${y(v).toFixed(1)}`).join(' ');
  const onMove = (e: React.MouseEvent<HTMLDivElement>) => {
    const b = e.currentTarget.getBoundingClientRect();
    setHover(Math.max(0, Math.min(values.length - 1, Math.round(((e.clientX - b.left) / b.width) * (values.length - 1)))));
  };
  return (
    <div className="spark" onMouseMove={onMove} onMouseLeave={() => setHover(null)}>
      <svg viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none" aria-hidden="true">
        <polygon points={`0,${H} ${line} ${W},${H}`} fill={color} opacity={0.1} />
        <polyline points={line} fill="none" stroke={color} strokeWidth={2} vectorEffect="non-scaling-stroke" strokeLinejoin="round" />
        {hover != null && <line x1={x(hover)} x2={x(hover)} y1={0} y2={H} stroke="#9aa1a9" strokeWidth={1} vectorEffect="non-scaling-stroke" />}
      </svg>
      {hover != null && (
        <div className="spark-tip" style={{ left: `${(hover / (values.length - 1)) * 100}%` }}>
          <b>{labels[hover]}</b> · {fmt(values[hover])}
        </div>
      )}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ donut

function PlatformDonut({ r }: { r: Result }) {
  const navigate = useNavigate();
  const [hover, setHover] = useState<string | null>(null);
  const total = r.totals.total;
  // Colour follows the platform name (alphabetical slot), not its rank, so a range change never repaints it.
  const names = [...r.byPlatform.map((p) => p.key)].sort();
  const colorOf = (k: string) => (k === 'Other' ? '#9aa1a9' : SERIES[names.indexOf(k) % SERIES.length]);
  let rows: Row[] = r.byPlatform;
  if (rows.length > MAX_SLICES) {
    const rest = rows.slice(MAX_SLICES - 1);
    rows = [...rows.slice(0, MAX_SLICES - 1), {
      key: 'Other', success: 0, failed: 0, other: 0, statuses: {}, successAmount: {}, failedAmount: {}, otherAmount: {},
      total: rest.reduce((s, x) => s + x.total, 0),
    }];
  }
  const R = 62;
  const C = 2 * Math.PI * R;
  const GAP = rows.length > 1 ? 2 : 0;
  let offset = 0;
  const shown = hover ? rows.find((x) => x.key === hover) : null;
  return (
    <div className="rcard">
      <h3>Platform breakdown</h3>
      {total === 0 ? <p className="muted">No transactions in this range.</p> : (
        <div className="donut-wrap">
          <svg viewBox="0 0 160 160" className="donut" role="img" aria-label="Transactions by platform">
            <g transform="rotate(-90 80 80)">
              {rows.map((p) => {
                const len = (p.total / total) * C;
                const seg = (
                  <circle key={p.key} cx={80} cy={80} r={R} fill="none" stroke={colorOf(p.key)} strokeWidth={hover === p.key ? 24 : 20}
                    strokeDasharray={`${Math.max(len - GAP, 0.5)} ${C}`} strokeDashoffset={-offset}
                    onMouseEnter={() => setHover(p.key)} onMouseLeave={() => setHover(null)}
                    onClick={() => p.key !== 'Other' && navigate(listUrl(r.from, r.to, { platform: p.key }))}
                    style={{ cursor: p.key === 'Other' ? 'default' : 'pointer', transition: 'stroke-width .15s' }}>
                    <title>{`${p.key}: ${groupDigits(p.total)} (${fmtPct(pct(p.total, total))})`}</title>
                  </circle>
                );
                offset += len;
                return seg;
              })}
            </g>
            <text x={80} y={72} textAnchor="middle" className="donut-cap">{shown ? shown.key : 'Transactions'}</text>
            <text x={80} y={96} textAnchor="middle" className="donut-num">{groupDigits(shown ? shown.total : total)}</text>
          </svg>
          <table className="legend-table">
            <tbody>
              {rows.map((p) => (
                <tr key={p.key} className={hover === p.key ? 'on' : ''} onMouseEnter={() => setHover(p.key)} onMouseLeave={() => setHover(null)}>
                  <td><i className="dot-l" style={{ background: colorOf(p.key) }} /></td>
                  <td>{p.key === 'Other' ? <b>Other</b> : <Link to={listUrl(r.from, r.to, { platform: p.key })}><b>{p.key}</b></Link>}</td>
                  <td className="num">{groupDigits(p.total)}</td>
                  <td className="num muted">{fmtPct(pct(p.total, total))}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ timeline

type Step = { name: string; detail: string; state: 'done' | 'warn' | 'wait' };

function Timeline({ r, finishedAt }: { r: Result; finishedAt?: string | null }) {
  const a = r.accounting;
  const f = r.fetches[0];
  const passed = r.checks.filter((c) => c.passed).length;
  const ready = a?.state === 'READY';
  const notIn = a?.notIn ?? 0;
  const steps: Step[] = [
    { name: 'C&S fetch', detail: finishedAt ? `${fmtTime(finishedAt)} · ${groupDigits(f?.fetched ?? 0)} txns` : 'waiting', state: finishedAt ? 'done' : 'wait' },
    { name: 'Data checks', detail: `${passed} of ${r.checks.length} passed`, state: passed === r.checks.length ? 'done' : 'warn' },
    { name: 'Accounting lookup', detail: ready && a?.checkedAt ? `${fmtTime(a.checkedAt)} · ${a.collectionsScanned} collections` : ready ? 'not checked yet' : 'unavailable', state: ready && a?.checkedAt ? 'done' : ready ? 'wait' : 'warn' },
    { name: 'Matched', detail: ready ? `${groupDigits(a?.in ?? 0)} in accounting` : '—', state: ready && a?.checkedAt ? 'done' : 'wait' },
    { name: 'Discrepancies', detail: ready ? `${groupDigits(notIn)} not in accounting` : '—', state: !ready || !a?.checkedAt ? 'wait' : notIn === 0 && !a?.checking ? 'done' : 'warn' },
  ];
  const allGood = steps.every((s) => s.state === 'done');
  return (
    <div className="rcard">
      <h3>Reconciliation timeline</h3>
      <ol className="tline">
        {steps.map((s) => (
          <li key={s.name} className={s.state}>
            <span className="tl-dot">{s.state === 'done' ? '✓' : s.state === 'warn' ? '!' : '…'}</span>
            <span className="tl-name">{s.name}</span>
            <span className="tl-detail">{s.detail}</span>
          </li>
        ))}
      </ol>
      <div className={`tl-banner ${allGood ? 'ok' : 'attn'}`}>
        <span className="tl-dot">{allGood ? '✓' : '!'}</span>
        <div>
          <b>{allGood ? 'Every transaction is in accounting' : ready ? `${groupDigits(notIn)} transaction${notIn === 1 ? '' : 's'} not in accounting` : 'Accounting could not be checked'}</b>
          <div className="muted">{ready ? (a?.checkedAt ? `last checked ${fmtTime(a.checkedAt)} · rechecked every 3 minutes` : 'first check running') : a?.message}</div>
        </div>
        {ready && notIn > 0 && <Link className="btn-sm" to={listUrl(r.from, r.to, { accounting: 'NOT_IN' })}>View details</Link>}
      </div>
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ accounting ring

function AccountingRing({ r }: { r: Result }) {
  const a = r.accounting;
  const ready = a?.state === 'READY';
  const parts = [
    { key: 'IN', name: 'In accounting', n: a?.in ?? 0, color: 'var(--good)' },
    { key: 'NOT_IN', name: 'Not in accounting', n: a?.notIn ?? 0, color: 'var(--acc)' },
    { key: 'CHECKING', name: 'Checking', n: a?.checking ?? 0, color: '#c3c7cc' },
  ];
  const total = parts.reduce((s, p) => s + p.n, 0);
  const R = 58;
  const C = 2 * Math.PI * R;
  const shown = parts.filter((p) => p.n > 0);
  const GAP = shown.length > 1 ? 2 : 0;
  let offset = 0;
  const share = pct(a?.in ?? 0, (a?.in ?? 0) + (a?.notIn ?? 0));
  return (
    <div className="rcard">
      <h3>Accounting overview</h3>
      {!ready ? <p className="muted">{a?.message ?? 'Accounting not checked.'}</p> : (
        <div className="donut-wrap">
          <svg viewBox="0 0 160 160" className="donut" role="img" aria-label="Transactions in accounting">
            <circle cx={80} cy={80} r={R} fill="none" stroke="var(--muted-bg)" strokeWidth={12} />
            <g transform="rotate(-90 80 80)">
              {shown.map((p) => {
                const len = (p.n / Math.max(total, 1)) * C;
                const seg = <circle key={p.key} cx={80} cy={80} r={R} fill="none" stroke={p.color} strokeWidth={12}
                  strokeDasharray={`${Math.max(len - GAP, 0.5)} ${C}`} strokeDashoffset={-offset} strokeLinecap="butt" />;
                offset += len;
                return seg;
              })}
            </g>
            <text x={80} y={82} textAnchor="middle" className="donut-num big">{fmtPct(share)}</text>
            <text x={80} y={102} textAnchor="middle" className="donut-cap">in accounting</text>
          </svg>
          <table className="legend-table">
            <tbody>
              {parts.map((p) => (
                <tr key={p.key}>
                  <td><i className="dot-l" style={{ background: p.color }} /></td>
                  <td>{p.key === 'CHECKING' || p.n === 0 ? p.name : <Link to={listUrl(r.from, r.to, { accounting: p.key })}>{p.name}</Link>}</td>
                  <td className="num"><b>{groupDigits(p.n)}</b></td>
                  <td className="num muted">{fmtPct(pct(p.n, total))}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <div className="rcard-foot"><Link to={listUrl(r.from, r.to, {})}>View all transactions ›</Link></div>
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ tables

const STATUS_BADGE: Record<string, string> = { SUCCESS: 'good', FAILED: 'bad' };

function RecentTable({ r }: { r: Result }) {
  const navigate = useNavigate();
  const rows = r.latest.slice(0, 8);
  return (
    <div className="rcard">
      <h3>Recent transactions</h3>
      {rows.length === 0 ? <p className="muted">No transactions yet.</p> : (
        <div className="table-scroll">
          <table className="recent">
            <thead>
              <tr><th>Date &amp; time</th><th>Platform</th><th>Scheme</th><th className="num">Amount</th><th>Status</th><th>Accounting</th></tr>
            </thead>
            <tbody>
              {rows.map((t) => (
                <tr key={t.id + t.salesDateTime} className="txn-click" title="Open this transaction" onClick={() => navigate(listUrl(r.from, r.to, { q: t.id }))}>
                  <td style={{ whiteSpace: 'nowrap' }}>{t.salesDateTime.replace('T', ' ').slice(0, 19)}</td>
                  <td><span className="pill">{t.platformType}</span></td>
                  <td>{t.schemeCode}</td>
                  <td className="num" style={{ whiteSpace: 'nowrap' }}>{t.amount ? `${t.currency} ${groupDigits(t.amount)}` : '—'}</td>
                  <td><span className={`badge ${STATUS_BADGE[t.txnStatus] ?? 'warn'}`}>{label(t.txnStatus)}</span></td>
                  <td><AccountingBadge mark={t.accounting} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <div className="rcard-foot"><Link to={listUrl(r.from, r.to, {})}>View all {groupDigits(r.totals.total)} transactions ›</Link></div>
    </div>
  );
}

function PlatformList({ r }: { r: Result }) {
  const names = [...r.byPlatform.map((p) => p.key)].sort();
  return (
    <div className="rcard">
      <h3>Platforms</h3>
      <div className="plist">
        {r.byPlatform.map((p) => {
          const amt = mainAmount(p.successAmount);
          return (
            <Link key={p.key} to={listUrl(r.from, r.to, { platform: p.key })} className="plist-row">
              <span className="plist-avatar" style={{ background: SERIES[names.indexOf(p.key) % SERIES.length] }}>{p.key.slice(0, 2)}</span>
              <span className="plist-name">
                <b>{p.key}</b>
                <small>
                  {groupDigits(p.total)} txns · {groupDigits(p.success)} approved
                  {p.notInAccounting ? <> · <span className="txt-acc">{p.notInAccounting} not in acc.</span></> : null}
                </small>
              </span>
              <span className="plist-amt">
                <b>{amt ? `${amt[0]} ${groupDigits(amt[1].toFixed(2))}` : '—'}</b>
                <small>approved amount</small>
              </span>
              <span className="plist-chev">›</span>
            </Link>
          );
        })}
      </div>
      <div className="rcard-foot"><Link to={listUrl(r.from, r.to, {})}>View all transactions ›</Link></div>
    </div>
  );
}

import { Link } from 'react-router-dom';
import { groupDigits } from '../format';
import { listUrl, type Row, type Summary } from './CandsLive';

type Payout = { direction: string; status: string; count: number; net: string; merchants: number };
type Extra = {
  byLifecycle?: Row[];
  bySettlement?: Row[];
  byPaymentRelease?: Row[];
  byPaymentMode?: Row[];
  payout?: Payout[];
  merchants?: number;
};

const label = (k: string) => (k === '(missing)' ? 'not set' : k.replace(/_/g, ' '));
const rupees = (v: number) => '₹' + groupDigits(v.toFixed(2));

/** One breakdown as horizontal bars (count and share); a bar opens the matching C&S transactions. */
function Bars({ title, rows, field, from, to, total }: { title: string; rows?: Row[]; field: string; from: string; to: string; total: number }) {
  const list = rows ?? [];
  const max = Math.max(1, ...list.map((r) => r.total));
  return (
    <div className="rcard">
      <h3>{title}</h3>
      {list.length === 0 ? <p className="muted">No data.</p> : (
        <ul className="ov-bars">
          {list.map((r) => {
            const pct = total ? (r.total / total) * 100 : 0;
            return (
              <li key={r.key}>
                <Link to={listUrl(from, to, r.key === '(missing)' ? {} : { [field]: r.key })} title={`${groupDigits(r.total)} transactions – open them`}
                  className={r.key === '(missing)' ? 'none' : ''}>
                  <span className="ov-name">{label(r.key)}</span>
                  <span className="ov-track"><i style={{ width: `${(r.total / max) * 100}%` }} /></span>
                  <span className="ov-val">{groupDigits(r.total)}<small>{pct.toFixed(pct < 10 ? 1 : 0)}%</small></span>
                </Link>
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}

/** C&S overview on the dashboard: life cycle, settlement, payment release and payout to merchants. */
export default function CandsOverview({ data }: { data: Summary | null }) {
  const r = data?.result as (NonNullable<Summary['result']> & Extra) | undefined;
  if (!r || !r.byLifecycle) return null;
  const total = r.totals.total;
  const payout = r.payout ?? [];
  const sum = (dir: string, st?: string) => payout.filter((p) => p.direction === dir && (!st || p.status === st)).reduce((a, p) => a + Number(p.net), 0);
  const settled = (r.bySettlement ?? []).find((x) => x.key === 'SETTLED')?.total ?? 0;
  const platforms = r.byPlatform.length;

  return (
    <section className="ov">
      <div className="ov-head">
        <h2>C&amp;S overview</h2>
        <span className="muted">{r.from === r.to ? r.from : `${r.from} → ${r.to}`} · from the C&amp;S application</span>
      </div>
      <div className="ov-stats">
        <div><span>Transactions</span><b>{groupDigits(total)}</b><small>{platforms} platform{platforms === 1 ? '' : 's'}</small></div>
        <div><span>Merchants</span><b>{groupDigits(r.merchants ?? 0)}</b><small>with transactions</small></div>
        <div><span>Settled</span><b>{total ? ((settled / total) * 100).toFixed(1) : '0'}%</b><small>{groupDigits(settled)} of {groupDigits(total)}</small></div>
        <div><span>Paid to merchants</span><b>{rupees(sum('CREDIT', 'COMPLETED'))}</b><small>credit, released</small></div>
        <div className={sum('CREDIT', 'PENDING') > 0 ? 'warn' : ''}><span>Pending payout</span><b>{rupees(sum('CREDIT', 'PENDING'))}</b><small>credit, not released yet</small></div>
        <div><span>Recovered from merchants</span><b>{rupees(sum('DEBIT'))}</b><small>debit</small></div>
      </div>
      <div className="ov-grid">
        <Bars title="Life cycle stage" rows={r.byLifecycle} field="lifeCycleStatus" from={r.from} to={r.to} total={total} />
        <Bars title="Settlement status" rows={r.bySettlement} field="settlementStatus" from={r.from} to={r.to} total={total} />
        <Bars title="Payment release status" rows={r.byPaymentRelease} field="paymentReleaseStatusEnum" from={r.from} to={r.to} total={total} />
        <Bars title="Payment mode" rows={r.byPaymentMode} field="paymentMode" from={r.from} to={r.to} total={total} />
      </div>
      <div className="rcard ov-payout">
        <h3>Payout to merchants</h3>
        {payout.length === 0 ? <p className="muted">No payment data in these dates.</p> : (
          <table className="recent">
            <thead><tr><th>Credit / debit</th><th>Payment release</th><th className="num">Transactions</th><th className="num">Merchants</th><th className="num">Net amount</th><th /></tr></thead>
            <tbody>
              {payout.map((p) => (
                <tr key={p.direction + p.status}>
                  <td><b>{p.direction === 'CREDIT' ? 'Credit to merchant' : p.direction === 'DEBIT' ? 'Debit from merchant' : p.direction}</b></td>
                  <td><span className={`badge ${p.status === 'COMPLETED' ? 'good' : p.status === 'PENDING' ? 'warn' : 'muted'}`}>{label(p.status)}</span></td>
                  <td className="num">{groupDigits(p.count)}</td>
                  <td className="num">{groupDigits(p.merchants)}</td>
                  <td className="num">{rupees(Number(p.net))}</td>
                  <td><Link to={listUrl(r.from, r.to, { dbOrcrToMerchant: p.direction, ...(p.status === '(missing)' ? {} : { paymentReleaseStatusEnum: p.status }) })}>transactions ›</Link></td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        <div className="rcard-foot"><Link to={`/payments?from=${r.from}&to=${r.to}`}>Open Payments ›</Link></div>
      </div>
    </section>
  );
}

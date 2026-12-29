import { useState } from 'react';
import { Link } from 'react-router-dom';
import { groupDigits } from '../format';
import { listUrl, Row, Summary } from './CandsLive';

/** Status colours (fixed status palette): success = good, failed = critical, other = neutral grey. Never colour alone: every slice has a ✓ / ✕ / • label. */
const PARTS = [
  { key: 'success', label: 'Success', icon: '✓', color: '#0aac23' },
  { key: 'failed', label: 'Failed', icon: '✕', color: '#dc3c3d' },
  { key: 'other', label: 'Other', icon: '•', color: '#a3a9b4' },
] as const;
type Part = (typeof PARTS)[number]['key'];

const rate = (n: number, d: number) => (d === 0 ? '—' : `${((n * 100) / d).toFixed((n * 100) / d >= 99.95 || n === 0 ? 0 : 1)}%`);
const inr = (m?: Record<string, string>) => (m && m.INR ? `₹${groupDigits(Number(m.INR).toFixed(2))}` : '');

/** Donut of success / failed / other with a 2px surface gap between slices and the total in the middle. */
function Donut({ row, size, onHover, hover }: { row: Row; size: number; hover: Part | null; onHover: (p: Part | null) => void }) {
  const stroke = size * 0.16;
  const r = (size - stroke) / 2 - 2;
  const c = 2 * Math.PI * r;
  const total = row.total || 1;
  const parts = PARTS.map((p) => ({ ...p, n: row[p.key] })).filter((p) => p.n > 0);
  const gap = parts.length > 1 ? 2 : 0;
  let at = 0;
  return (
    <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} role="img"
      aria-label={`${row.key}: ${PARTS.map((p) => `${row[p.key]} ${p.label.toLowerCase()}`).join(', ')}`}>
      <circle cx={size / 2} cy={size / 2} r={r} fill="none" stroke="#eef0f4" strokeWidth={stroke} />
      {parts.map((p) => {
        const len = (p.n / total) * c;
        const seg = (
          <circle key={p.key} cx={size / 2} cy={size / 2} r={r} fill="none" stroke={p.color}
            strokeWidth={hover === p.key ? stroke + 4 : stroke}
            strokeDasharray={`${Math.max(len - gap, 0.5)} ${c}`} strokeDashoffset={-at}
            transform={`rotate(-90 ${size / 2} ${size / 2})`}
            opacity={hover && hover !== p.key ? 0.35 : 1}
            style={{ cursor: 'pointer', transition: 'opacity .15s, stroke-width .15s' }}
            onMouseEnter={() => onHover(p.key)} onMouseLeave={() => onHover(null)}>
            <title>{`${p.label}: ${groupDigits(p.n)} of ${groupDigits(row.total)} (${rate(p.n, row.total)})`}</title>
          </circle>
        );
        at += len;
        return seg;
      })}
      <text x="50%" y="47%" textAnchor="middle" className="pie-total" style={{ fontSize: size * 0.17 }}>{groupDigits(row.total)}</text>
      <text x="50%" y="61%" textAnchor="middle" className="pie-sub" style={{ fontSize: Math.max(10, size * 0.075) }}>transactions</text>
    </svg>
  );
}

function Legend({ row, hover, onHover }: { row: Row; hover: Part | null; onHover: (p: Part | null) => void }) {
  return (
    <ul className="pie-legend">
      {PARTS.filter((p) => p.key !== 'other' || row.other > 0).map((p) => (
        <li key={p.key} className={hover === p.key ? 'on' : ''} onMouseEnter={() => onHover(p.key)} onMouseLeave={() => onHover(null)}>
          <i style={{ background: p.color }} />
          <span>{p.icon} {p.label}</span>
          <b>{groupDigits(row[p.key])}</b>
          <small>{rate(row[p.key], row.total)}</small>
        </li>
      ))}
    </ul>
  );
}

function ProcessorCard({ row, from, to, big }: { row: Row; from: string; to: string; big?: boolean }) {
  const [hover, setHover] = useState<Part | null>(null);
  const all = row.key === 'All processors';
  return (
    <div className={`pie-card${big ? ' big' : ''}`}>
      <div className="pie-head">
        <h4>{all ? row.key : <Link to={listUrl(from, to, { platform: row.key })}>{row.key}</Link>}</h4>
        <span className={`pie-rate ${row.failed > 0 ? 'bad' : 'good'}`}>{rate(row.success, row.total)} success</span>
      </div>
      <div className="pie-body">
        <Donut row={row} size={big ? 150 : 120} hover={hover} onHover={setHover} />
        <Legend row={row} hover={hover} onHover={setHover} />
      </div>
      {inr(row.successAmount) && <div className="pie-amt">Approved {inr(row.successAmount)}{inr(row.failedAmount) && <> · failed {inr(row.failedAmount)}</>}</div>}
    </div>
  );
}

/** Dashboard: success and failed transactions, overall and per processor (C&S platform type), as donuts plus a table. */
export default function ProcessorPies({ data }: { data: Summary | null }) {
  const r = data?.result;
  if (!r || !r.byPlatform?.length) return null;
  const rows = [...r.byPlatform].sort((a, b) => b.total - a.total);
  const overall: Row = { ...r.totals, key: 'All processors' };
  return (
    <div className="rcard pie-section">
      <div className="ov-head">
        <h2>Success and failed transactions by processor</h2>
        <span className="muted">{r.from === r.to ? r.from : `${r.from} → ${r.to}`}</span>
      </div>
      <div className="pie-grid">
        <ProcessorCard row={overall} from={r.from} to={r.to} big />
        {rows.map((p) => <ProcessorCard key={p.key} row={p} from={r.from} to={r.to} />)}
      </div>
      <details className="pie-table">
        <summary>Show as table</summary>
        <table className="table">
          <thead><tr><th>Processor</th><th className="num">Total</th><th className="num">✓ Success</th><th className="num">✕ Failed</th><th className="num">Other</th><th className="num">Success rate</th></tr></thead>
          <tbody>
            {rows.map((p) => (
              <tr key={p.key}>
                <td><Link to={listUrl(r.from, r.to, { platform: p.key })}>{p.key}</Link></td>
                <td className="num">{groupDigits(p.total)}</td>
                <td className="num">{groupDigits(p.success)}</td>
                <td className="num">{groupDigits(p.failed)}</td>
                <td className="num">{groupDigits(p.other)}</td>
                <td className="num">{rate(p.success, p.total)}</td>
              </tr>
            ))}
            <tr className="total"><td><b>All processors</b></td><td className="num"><b>{groupDigits(overall.total)}</b></td><td className="num"><b>{groupDigits(overall.success)}</b></td>
              <td className="num"><b>{groupDigits(overall.failed)}</b></td><td className="num"><b>{groupDigits(overall.other)}</b></td><td className="num"><b>{rate(overall.success, overall.total)}</b></td></tr>
          </tbody>
        </table>
      </details>
    </div>
  );
}

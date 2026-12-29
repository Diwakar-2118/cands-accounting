import { useState } from 'react';
import { Link } from 'react-router-dom';
import { txnBase } from './txnLinks';

const KEY = 'csa.auth';

/**
 * Downloads one scheme file, report or payment file exactly as C&S serves it (.ipm, .blk, .txt, .csv, .xlsx …),
 * through the platform's read-only pass-through.
 */
export function CandsFileButton({ date, name, flag }: { date?: string | null; name: string; flag?: string | null }) {
  const [state, setState] = useState<'idle' | 'busy' | 'error'>('idle');
  const [why, setWhy] = useState('');
  const ready = !!date && !!flag;

  const go = async (e: React.MouseEvent) => {
    e.stopPropagation();
    if (!ready || state === 'busy') return;
    setState('busy');
    try {
      const auth = sessionStorage.getItem(KEY);
      const res = await fetch(`/api/cands-api/files/download?${new URLSearchParams({ date: date!.slice(0, 10), name, flag: flag! })}`,
        { headers: { Accept: '*/*', ...(auth ? { Authorization: `Basic ${auth}` } : {}) } });
      if (!res.ok) throw new Error((await res.text()) || `HTTP ${res.status}`);
      const cd = res.headers.get('content-disposition') ?? '';
      const fileName = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(cd)?.[1] ?? name;
      const url = URL.createObjectURL(await res.blob());
      const a = document.createElement('a');
      a.href = url;
      a.download = decodeURIComponent(fileName);
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      setState('idle');
    } catch (x) {
      setWhy(x instanceof Error ? x.message : String(x));
      setState('error');
    }
  };

  return (
    <button type="button" className={`row-dl${state === 'error' ? ' err' : ''}`} disabled={!ready || state === 'busy'} onClick={go}
      title={state === 'error' ? `Not downloaded: ${why}` : `Download ${name} from C&S`}>
      {state === 'busy' ? 'Downloading…' : state === 'error' ? '✕ Retry' : '⤓ Download'}
    </button>
  );
}

export type FileTxn = {
  id: string; rrn?: string; arn?: string; sale?: string; amount?: number | null; currency?: string;
  merchantName?: string; merchantNumber?: string; terminalNumber?: string; scheme?: string; txnStatus?: string; lifeCycleStatus?: string;
};

const SHOWN = 200;
const money = (v?: number | null) => (v == null ? '–' : '₹' + v.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }));
const when = (iso?: string) => (iso ? `${iso.slice(8, 10)}/${iso.slice(5, 7)}/${iso.slice(0, 4)} ${iso.slice(11, 16)}` : '–');
const minus30 = (day: string) => {
  const d = new Date(day + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() - 30);
  return d.toISOString().slice(0, 10);
};

/** The C&S transactions a file carries (the day-before sales of its file group). */
export function FileTxns({ txns, count, amount, salesDay, caption }: {
  txns?: FileTxn[]; count?: number; amount?: number; salesDay?: string; caption?: string;
}) {
  if (!txns) return null;
  if (!txns.length) return <p className="muted ft-empty">No eligible C&amp;S transactions{salesDay ? ` on ${when(salesDay).slice(0, 10)}` : ''}.</p>;
  const to = salesDay ?? txns[0].sale?.slice(0, 10) ?? '';
  return (
    <div className="ft-wrap" onClick={(e) => e.stopPropagation()}>
      <div className="ft-head">
        <b>{count ?? txns.length} C&amp;S transaction{(count ?? txns.length) === 1 ? '' : 's'}</b>
        {amount != null && <span> · {money(amount)}</span>}
        {caption && <span className="muted"> · {caption}</span>}
      </div>
      <table className="ae-sub ft-table">
        <thead>
          <tr><th>Sale time</th><th>RRN</th><th>ARN</th><th>Merchant</th><th>Terminal</th><th className="num">Amount</th><th>Status</th><th /></tr>
        </thead>
        <tbody>
          {txns.slice(0, SHOWN).map((t) => (
            <tr key={t.id}>
              <td>{when(t.sale)}</td>
              <td className="mono">{t.rrn ?? '–'}</td>
              <td className="mono">{t.arn ?? '–'}</td>
              <td>{t.merchantName ?? '–'}<br /><small className="muted mono">{t.merchantNumber}</small></td>
              <td className="mono">{t.terminalNumber ?? '–'}</td>
              <td className="num">{money(t.amount)}</td>
              <td>{t.txnStatus ?? '–'}<br /><small className="muted">{t.lifeCycleStatus}</small></td>
              <td>{t.rrn && to ? <Link to={`${txnBase()}?${new URLSearchParams({ from: minus30(to), to, rrn: t.rrn })}`}>View ›</Link> : null}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {txns.length > SHOWN && <small className="muted">First {SHOWN} of {txns.length} shown.</small>}
    </div>
  );
}

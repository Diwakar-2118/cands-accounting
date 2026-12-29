import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { get, qs } from '../api';
import { txnBase } from '../txnLinks';
import { isAdmin, useMe } from '../App';
import { Card } from '../components';
import { groupDigits, istDate } from '../format';
import { AccountingBadge } from './AccountingBadge';

export type Row = {
  key: string;
  success: number;
  failed: number;
  other: number;
  total: number;
  statuses: Record<string, number>;
  inAccounting?: number;
  notInAccounting?: number;
  successAmount: Record<string, string>;
  failedAmount: Record<string, string>;
  otherAmount: Record<string, string>;
  codes?: string;
  note?: string;
};
export type Txn = {
  id: string;
  salesDateTime: string;
  platformType: string;
  schemeCode: string;
  txnStatus: string;
  amount: string;
  currency: string;
  accounting?: string;
};
export type Accounting = {
  state: 'READY' | 'UNAVAILABLE';
  message?: string;
  in?: number;
  notIn?: number;
  checking?: number;
  collectionsScanned?: number;
  archivesSearched?: boolean;
  ms?: number;
  checkedAt?: string;
  database?: string;
};
export type Result = {
  from: string;
  to: string;
  fetches: { status: string; totalCount: number; fetched: number; pages: number; ms: number }[];
  checks: { name: string; passed: boolean; detail?: string }[];
  byPlatform: Row[];
  byScheme: Row[];
  byGroup: Row[];
  byStatus: Row[];
  byPlatformScheme: Row[];
  latest: Txn[];
  accounting?: Accounting;
  series?: { unit: 'HOUR' | 'DAY'; points: Row[] };
  totals: Row & { approvalRate: string | null };
};
export type Summary = {
  state: 'LOADING' | 'READY' | 'ERROR' | 'NOT_CONFIGURED';
  live?: boolean;
  message?: string;
  environment?: string;
  error?: string | null;
  finishedAt?: string | null;
  result?: Result | null;
};

const LIVE_POLL_MS = 30_000;

/** Link to the transaction list for these dates and filters. */
export const listUrl = (from: string, to: string, f: Record<string, string | undefined>) =>
  `${txnBase()}${qs({ from, to, ...f })}`;

export const money = (m?: Record<string, string>) =>
  !m || Object.keys(m).length === 0 ? '—' : Object.entries(m).map(([c, v]) => `${c} ${groupDigits(v)}`).join(' · ');

const statusTone = (s: string) => (s === 'SUCCESS' ? 'txt-good' : s === 'FAILED' ? 'txt-bad' : 'txt-warn');

/** Quick ranges; "Today" is live (re-fetched every minute by the server, polled every 30 s here). */
export const RANGES: { label: string; range: () => [string, string] }[] = [
  { label: 'Today', range: () => [istDate(0), istDate(0)] },
  { label: 'Yesterday', range: () => [istDate(1), istDate(1)] },
  { label: 'Last 7 days', range: () => [istDate(6), istDate(0)] },
  { label: 'This month', range: () => [istDate(0).slice(0, 8) + '01', istDate(0)] },
];

/** The live C&S summary for a date range: polls while loading, and every 30 s while the range includes today. */
export function useCandsSummary(from: string, to: string) {
  const [data, setData] = useState<Summary | null>(null);
  const [error, setError] = useState<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>();
  const load = (refresh = false) => {
    clearTimeout(timer.current);
    setError(null);
    get<Summary>(`/api/cands-api/summary${qs({ from, to, refresh: refresh ? 'true' : undefined })}`)
      .then((s) => {
        setData(s);
        const next = s.state === 'LOADING' ? 3000 : s.live ? LIVE_POLL_MS : 0;
        if (next) timer.current = setTimeout(() => load(), next);
      })
      .catch((e) => {
        setError((e as Error).message);
        timer.current = setTimeout(() => load(), LIVE_POLL_MS);
      });
  };
  useEffect(() => {
    load();
    return () => clearTimeout(timer.current);
  }, [from, to]);
  return { data, error, loading: data?.state === 'LOADING', refresh: () => load(true) };
}

/** Detail tables under the overview: counts by platform, scheme and status, data checks, latest transactions. */
export default function CandsDetails({ data }: { data: Summary | null }) {
  const me = useMe();
  const [showCross, setShowCross] = useState(false);
  const [showLatest, setShowLatest] = useState(false);
  const r = data?.result;
  if (data?.state === 'NOT_CONFIGURED') {
    return (
      <div className="card muted">
        {data.message}
        {isAdmin(me) && <> – <Link to="/setup">open Configuration</Link></>}
      </div>
    );
  }
  if (!r || r.totals.total === 0) return null;
  return (
    <Card title="Breakdown" sub="click a row to open those transactions">
      <div className="split-live">
        <CountTable title="By platform type" rows={r.byPlatform} link={(k) => listUrl(r.from, r.to, { platform: k })} />
        <CountTable title="By scheme" rows={r.byGroup} showCodes link={(k) => listUrl(r.from, r.to, { group: k })} />
      </div>
      <div className="split-live" style={{ marginTop: 12 }}>
        <CountTable title="By transaction status" rows={r.byStatus} link={(k) => listUrl(r.from, r.to, { status: k })} />
        <div className="sub-card">
          <h3 className="sub-h" style={{ marginTop: 0 }}>Data checks</h3>
          <span className="chips" style={{ margin: 0, flexWrap: 'wrap' }}>
            {r.checks.map((c) => (
              <span key={c.name} className={`chip ${c.passed ? 'ok' : 'bad'}`} title={c.detail}>
                {c.passed ? '✓' : '✕'} {c.name}{!c.passed && c.detail ? ` (${c.detail})` : ''}
              </span>
            ))}
          </span>
          <p className="muted" style={{ fontSize: 12, marginBottom: 0 }}>
            {r.fetches.map((f) => `${groupDigits(f.fetched)} of ${groupDigits(f.totalCount)} records · ${f.pages} page(s) · ${(f.ms / 1000).toFixed(1)} s`).join(' · ')}
          </p>
        </div>
      </div>
      <div style={{ marginTop: 10, display: 'flex', gap: 16, flexWrap: 'wrap' }}>
        <button className="link" onClick={() => setShowLatest(!showLatest)}>
          {showLatest ? '▾' : '▸'} Latest 50 transactions
        </button>
        <button className="link" onClick={() => setShowCross(!showCross)}>
          {showCross ? '▾' : '▸'} Platform × scheme ({r.byPlatformScheme.length})
        </button>
      </div>
      {showLatest && <LatestTable rows={r.latest} />}
      {showCross && (
        <CountTable
          title=""
          rows={r.byPlatformScheme}
          link={(k) => {
            const [platform, scheme] = k.split(' / ');
            return listUrl(r.from, r.to, { platform, scheme });
          }}
        />
      )}
    </Card>
  );
}

function LatestTable({ rows }: { rows: Txn[] }) {
  return (
    <div className="sub-card" style={{ marginTop: 8, maxHeight: 360, overflow: 'auto' }}>
      <table className="count-table">
        <thead>
          <tr>
            <th>Time</th>
            <th>Transaction id</th>
            <th>Platform</th>
            <th>Scheme</th>
            <th>Status</th>
            <th className="num">Amount</th>
            <th>Accounting</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((t) => (
            <tr key={t.id + t.salesDateTime}>
              <td className="mono" style={{ whiteSpace: 'nowrap' }}>{t.salesDateTime.replace('T', ' ').slice(0, 19)}</td>
              <td className="mono" style={{ fontSize: 12 }}>{t.id}</td>
              <td>{t.platformType}</td>
              <td>{t.schemeCode}</td>
              <td className={statusTone(t.txnStatus)}><b>{t.txnStatus === '(missing)' ? 'no status' : t.txnStatus}</b></td>
              <td className="num" style={{ whiteSpace: 'nowrap' }}>{t.amount ? `${t.currency} ${groupDigits(t.amount)}` : '—'}</td>
              <td><AccountingBadge mark={t.accounting} /></td>
            </tr>
          ))}
        </tbody>
      </table>
      {rows.length === 50 && <p className="muted" style={{ fontSize: 12, margin: '6px 0 0' }}>Newest 50 shown; the counts above include every record.</p>}
    </div>
  );
}

function CountTable({ title, rows, showCodes, link }: { title: string; rows: Row[]; showCodes?: boolean; link?: (key: string) => string }) {
  const navigate = useNavigate();
  const max = Math.max(1, ...rows.map((r) => r.total));
  const sum = rows.reduce(
    (a, r) => ({ s: a.s + r.success, f: a.f + r.failed, o: a.o + r.other, i: a.i + (r.inAccounting ?? 0), n: a.n + (r.notInAccounting ?? 0) }),
    { s: 0, f: 0, o: 0, i: 0, n: 0 },
  );
  return (
    <div className="sub-card">
      {title && <h3 className="sub-h" style={{ marginTop: 0 }}>{title}</h3>}
      <table className="count-table">
        <thead>
          <tr>
            <th>{showCodes ? 'Scheme' : 'Name'}</th>
            <th className="num">Approved</th>
            <th className="num">Failed</th>
            <th className="num">Other</th>
            <th className="num">Total</th>
            <th className="num" title="Transactions with an accounting entry">In acc.</th>
            <th className="num" title="Transactions without any accounting entry">Not in acc.</th>
            <th style={{ width: '20%' }} aria-label="share" />
            <th className="num">Approved amount</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => {
            const others = Object.entries(r.statuses ?? {}).filter(([s]) => s !== 'SUCCESS' && s !== 'FAILED');
            return (
              <tr
                key={r.key}
                className={`${r.total === 0 ? 'zero' : ''} ${link && r.total > 0 ? 'clickable' : ''}`}
                onClick={link && r.total > 0 ? () => navigate(link(r.key)) : undefined}
                title={link && r.total > 0 ? 'Show these transactions' : undefined}
              >
                <td>
                  {link && r.total > 0
                    ? <Link to={link(r.key)} onClick={(e) => e.stopPropagation()}><b>{r.key === '(missing)' ? 'no status' : r.key}</b></Link>
                    : <b>{r.key === '(missing)' ? 'no status' : r.key}</b>}
                  {showCodes && <div className="muted mono" style={{ fontSize: 11 }}>{r.codes || '—'}{r.note && <span className="txt-warn"> · {r.note}</span>}</div>}
                </td>
                <td className="num txt-good">{groupDigits(r.success)}</td>
                <td className="num txt-bad">{groupDigits(r.failed)}</td>
                <td className="num txt-warn" title={others.map(([s, n]) => `${s} ${n}`).join(' · ')}>{groupDigits(r.other)}</td>
                <td className="num"><b>{groupDigits(r.total)}</b></td>
                <td className="num txt-good">{r.inAccounting == null ? '—' : groupDigits(r.inAccounting)}</td>
                <td className="num txt-acc">
                  {r.notInAccounting == null ? '—' : link && r.notInAccounting > 0
                    ? <Link to={link(r.key) + '&accounting=NOT_IN'} onClick={(e) => e.stopPropagation()} className="txt-acc"><b>{groupDigits(r.notInAccounting)}</b></Link>
                    : groupDigits(r.notInAccounting)}
                </td>
                <td>
                  <div className="sf-bar" title={`${r.success} approved · ${r.failed} failed · ${r.other} other`}>
                    <i className="s" style={{ width: `${(r.success / max) * 100}%` }} />
                    <i className="f" style={{ width: `${(r.failed / max) * 100}%` }} />
                    <i className="o" style={{ width: `${(r.other / max) * 100}%` }} />
                  </div>
                </td>
                <td className="num" style={{ whiteSpace: 'nowrap' }}>{money(r.successAmount)}</td>
              </tr>
            );
          })}
        </tbody>
        <tfoot>
          <tr>
            <td>Total</td>
            <td className="num txt-good">{groupDigits(sum.s)}</td>
            <td className="num txt-bad">{groupDigits(sum.f)}</td>
            <td className="num txt-warn">{groupDigits(sum.o)}</td>
            <td className="num">{groupDigits(sum.s + sum.f + sum.o)}</td>
            <td className="num txt-good">{groupDigits(sum.i)}</td>
            <td className="num txt-acc">{groupDigits(sum.n)}</td>
            <td />
            <td />
          </tr>
        </tfoot>
      </table>
    </div>
  );
}

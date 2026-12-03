import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { qs } from '../api';
import { Card, ErrorBox, Status, useApi } from '../components';
import { fmtDateTime, groupDigits, humanize } from '../format';

type Group = {
  name: string;
  count: number;
  success: number;
  failed: number;
  pending: number;
  unclassified: number;
  posted: number;
  notInAccounting: number;
  accountingMismatch: number;
  amountByCurrency: Record<string, string>;
  successAmountByCurrency: Record<string, string>;
};

type Header = {
  available: boolean;
  message?: string;
  executionId?: string;
  businessDate?: string;
  transactionModuleStatus?: string;
  accountingValidated?: boolean;
  accountingNote?: string;
};

type Overview = Header & {
  totals?: Group;
  schemeConfigured?: boolean;
  schemeNote?: string;
  schemes?: Group[];
  processors?: Group[];
};

type Row = {
  transactionId: string | null;
  transactionDate: string | null;
  rrn: string | null;
  merchantName: string | null;
  scheme: string | null;
  processor: string | null;
  transactionStatus: string | null;
  statusClass: string;
  amount: string | null;
  currency: string | null;
  accountingStatus: string;
};

type Page = Header & { total?: number; offset?: number; rows?: Row[] };

// Categorical slots (validated reference palette), assigned in the configured scheme order – never cycled.
const SLOTS = ['#257de0', '#f47230', '#00b894', '#f2a600', '#ee7fac', '#008a17', '#6a4ce2', '#ec4647'];
const UNMAPPED = '#9aa1a9';
const PAGE = 100;

const money = (m?: Record<string, string>) =>
  m && Object.keys(m).length ? Object.entries(m).map(([c, v]) => `${c} ${groupDigits(v)}`).join(' · ') : '—';

const pct = (part: number, whole: number) => (whole ? `${((part / whole) * 100).toFixed(1)}%` : '—');

type Selection = { kind: 'scheme' | 'processor'; name: string } | null;
type Quick = '' | 'SUCCESS' | 'FAILED' | 'PENDING' | 'NOT_IN_ACCOUNTING';

export default function SchemeProcessorView() {
  const { data, error } = useApi<Overview>('/api/transaction-view/overview');
  const [sel, setSel] = useState<Selection>(null);
  const tableRef = useRef<HTMLDivElement>(null);

  const pick = (s: Selection) => {
    setSel(s);
    setTimeout(() => tableRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' }), 50);
  };

  const t = data?.totals;
  const schemes = data?.schemes ?? [];
  const colorOf = (name: string) => {
    const i = schemes.filter((s) => s.name !== 'Unmapped').findIndex((s) => s.name === name);
    return name === 'Unmapped' || i < 0 ? UNMAPPED : SLOTS[i % SLOTS.length];
  };

  return (
    <>
      <div className="topbar" style={{ marginTop: -6 }}>
        <div>
          <h1>Scheme &amp; Processor Transactions</h1>
          <div className="muted" style={{ fontSize: 13, marginTop: 4 }}>
            {data?.executionId ? (
              <>
                Business date {data.businessDate} · execution <span className="mono">{data.executionId}</span>
              </>
            ) : (
              'Scheme-wise and processor-wise transactions'
            )}
          </div>
        </div>
        {data?.transactionModuleStatus && <Status value={data.transactionModuleStatus} />}
      </div>
      <ErrorBox error={error} />
      {data && !data.available && <div className="banner">{data.message}</div>}
      {data?.accountingNote && (
        <div className="banner">Accounting availability not validated – {data.accountingNote}</div>
      )}

      {t && (
        <section className="grid kpis" style={{ marginBottom: 14 }}>
          <Tile label="Total transactions" value={t.count} sub={money(t.amountByCurrency)} />
          <Tile label="Successful" value={t.success} sub={pct(t.success, t.count)} tone="good" />
          <Tile label="Failed" value={t.failed} sub={pct(t.failed, t.count)} tone="bad" />
          <Tile label="Pending" value={t.pending} sub={pct(t.pending, t.count)} tone="warn" />
          <Tile
            label="Not in accounting"
            value={data?.accountingValidated ? t.notInAccounting : null}
            sub={data?.accountingValidated ? 'successful, no accounting entry' : 'accounting not validated'}
            tone="bad"
          />
        </section>
      )}

      {t && (
        <div className="grid two">
          <Card title="Scheme-wise transactions" sub="click a scheme to see its transactions">
            {!data?.schemeConfigured ? (
              <div className="banner">{data?.schemeNote}</div>
            ) : (
              <div className="scheme-split">
                <Donut groups={schemes} total={t.count} colorOf={colorOf} onPick={(n) => pick({ kind: 'scheme', name: n })} />
                <GroupTable
                  groups={schemes}
                  colorOf={colorOf}
                  accountingValidated={!!data?.accountingValidated}
                  selected={sel?.kind === 'scheme' ? sel.name : null}
                  onPick={(n) => pick({ kind: 'scheme', name: n })}
                />
              </div>
            )}
          </Card>
          <Card title="Processor-wise transactions" sub="click a processor to see its transactions">
            <div className="proc-list">
              {(data?.processors ?? []).map((p) => (
                <button
                  key={p.name}
                  className={`proc${sel?.kind === 'processor' && sel.name === p.name ? ' on' : ''}`}
                  onClick={() => pick({ kind: 'processor', name: p.name })}
                  title={`${p.name}: ${p.success} successful, ${p.failed} failed, ${p.pending} pending`}
                >
                  <span className="proc-head">
                    <strong>{p.name}</strong>
                    <span className="muted">{groupDigits(p.count)} transactions · {money(p.amountByCurrency)}</span>
                  </span>
                  <StatusBar g={p} />
                  <span className="proc-counts">
                    <span className="txt-good">✓ {groupDigits(p.success)} success</span>
                    <span className="txt-bad">✕ {groupDigits(p.failed)} failed</span>
                    {p.pending > 0 && <span className="txt-warn">◐ {groupDigits(p.pending)} pending</span>}
                    {data?.accountingValidated && (
                      <span className={p.notInAccounting ? 'txt-bad' : 'muted'}>{groupDigits(p.notInAccounting)} not in accounting</span>
                    )}
                    <span className="link">View transactions ›</span>
                  </span>
                </button>
              ))}
            </div>
          </Card>
        </div>
      )}

      <div ref={tableRef}>
        {sel && data?.executionId && (
          <TransactionsTable key={`${sel.kind}:${sel.name}`} sel={sel} executionId={data.executionId}
                             accountingValidated={!!data.accountingValidated} onClear={() => setSel(null)} />
        )}
      </div>
    </>
  );
}

function Tile({ label, value, sub, tone }: { label: string; value: number | null; sub?: string; tone?: 'good' | 'bad' | 'warn' }) {
  return (
    <div className={`kpi${tone ? ' tone-' + tone : ''}`}>
      <div className="label">{label}</div>
      <div className="value">{value === null ? '—' : groupDigits(value)}</div>
      {sub && <div className="reason">{sub}</div>}
    </div>
  );
}

/** Success / failed / pending split as one thin stacked bar with 2px gaps. */
function StatusBar({ g }: { g: Group }) {
  const parts = [
    ['good', g.success],
    ['bad', g.failed],
    ['warn', g.pending + g.unclassified],
  ] as const;
  return (
    <span className="status-bar" aria-hidden>
      {parts.filter(([, v]) => v > 0).map(([k, v]) => (
        <span key={k} className={`seg ${k}`} style={{ flexGrow: v }} />
      ))}
    </span>
  );
}

function Donut({ groups, total, colorOf, onPick }: { groups: Group[]; total: number; colorOf: (n: string) => string; onPick: (n: string) => void }) {
  const r = 70;
  const c = 2 * Math.PI * r;
  const shown = groups.filter((g) => g.count > 0);
  const gap = shown.length > 1 ? 2 : 0;
  let acc = 0;
  return (
    <svg viewBox="0 0 200 200" width="190" height="190" role="img" aria-label="Transactions by scheme">
      <g transform="rotate(-90 100 100)">
        {shown.map((g) => {
          const len = total ? (g.count / total) * c : 0;
          const seg = (
            <circle
              key={g.name}
              cx="100" cy="100" r={r} fill="none" stroke={colorOf(g.name)} strokeWidth="26"
              strokeDasharray={`${Math.max(0, len - gap)} ${c}`} strokeDashoffset={-acc}
              style={{ cursor: 'pointer' }} onClick={() => onPick(g.name)}
            >
              <title>{`${g.name}: ${g.count} (${pct(g.count, total)})`}</title>
            </circle>
          );
          acc += len;
          return seg;
        })}
      </g>
      <text x="100" y="94" textAnchor="middle" fontSize="12" fill="var(--ink-2)">Total</text>
      <text x="100" y="116" textAnchor="middle" fontSize="22" fontWeight="650" fill="var(--ink)">{groupDigits(total)}</text>
    </svg>
  );
}

function GroupTable({ groups, colorOf, accountingValidated, selected, onPick }: {
  groups: Group[]; colorOf: (n: string) => string; accountingValidated: boolean; selected: string | null; onPick: (n: string) => void;
}) {
  return (
    <div className="table-scroll" style={{ flex: 1 }}>
      <table>
        <thead>
          <tr>
            <th>Scheme</th>
            <th className="num">Total</th>
            <th className="num">Success</th>
            <th className="num">Failed</th>
            {accountingValidated && <th className="num wrap-th">Not in<br />accounting</th>}
            <th className="num">Amount</th>
          </tr>
        </thead>
        <tbody>
          {groups.map((g) => (
            <tr key={g.name} className={`clickable${selected === g.name ? ' sel' : ''}`} onClick={() => onPick(g.name)}>
              <td>
                <span className="dot" style={{ background: colorOf(g.name) }} /> {g.name}
              </td>
              <td className="num">{groupDigits(g.count)}</td>
              <td className="num txt-good">{groupDigits(g.success)}</td>
              <td className="num txt-bad">{groupDigits(g.failed)}</td>
              {accountingValidated && <td className={`num${g.notInAccounting ? ' txt-bad' : ''}`}>{groupDigits(g.notInAccounting)}</td>}
              <td className="num">{money(g.amountByCurrency)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

const STATUS_BADGE: Record<string, [string, string]> = {
  SUCCESS: ['good', '✓ Success'],
  FAILED: ['bad', '✕ Failed'],
  PENDING: ['warn', '◐ Pending'],
  UNCLASSIFIED: ['muted', 'Unclassified'],
};
const ACC_BADGE: Record<string, [string, string]> = {
  POSTED: ['good', '✓ In accounting'],
  NOT_IN_ACCOUNTING: ['bad', '✕ Not in accounting'],
  ACCOUNTING_MISMATCH: ['bad', '! Entry mismatch'],
  NOT_REQUIRED: ['muted', 'Not required'],
  NOT_VALIDATED: ['muted', 'Not validated'],
};

function TransactionsTable({ sel, executionId, accountingValidated, onClear }: {
  sel: NonNullable<Selection>; executionId: string; accountingValidated: boolean; onClear: () => void;
}) {
  const [quick, setQuick] = useState<Quick>('');
  const [offset, setOffset] = useState(0);
  useEffect(() => setOffset(0), [quick]);
  const path = `/api/transaction-view/transactions${qs({
    executionId,
    [sel.kind]: sel.name,
    status: quick && quick !== 'NOT_IN_ACCOUNTING' ? quick : undefined,
    accounting: quick === 'NOT_IN_ACCOUNTING' ? 'NOT_IN_ACCOUNTING' : undefined,
    offset,
    limit: PAGE,
  })}`;
  const { data, error, loading } = useApi<Page>(path);
  const total = data?.total ?? 0;
  const quicks: [Quick, string][] = [
    ['', 'All'],
    ['SUCCESS', 'Success'],
    ['FAILED', 'Failed'],
    ['PENDING', 'Pending'],
    ...(accountingValidated ? ([['NOT_IN_ACCOUNTING', 'Not in accounting']] as [Quick, string][]) : []),
  ];
  return (
    <Card
      title={`${sel.name} transactions`}
      sub={`${humanize(sel.kind)} · ${groupDigits(total)} transactions`}
      actions={<button onClick={onClear}>Close</button>}
    >
      <div className="tabs">
        {quicks.map(([k, label]) => (
          <button key={k || 'all'} className={quick === k ? 'on' : ''} onClick={() => setQuick(k)}>{label}</button>
        ))}
      </div>
      <ErrorBox error={error} />
      <div className="table-scroll">
        <table>
          <thead>
            <tr>
              <th>Transaction ID</th>
              <th>Date &amp; time</th>
              <th>{sel.kind === 'scheme' ? 'Processor' : 'Scheme'}</th>
              <th>Merchant</th>
              <th>RRN</th>
              <th className="num">Amount</th>
              <th>Status</th>
              <th>Accounting</th>
            </tr>
          </thead>
          <tbody>
            {(data?.rows ?? []).map((r, i) => {
              const [tone, label] = STATUS_BADGE[r.statusClass] ?? ['muted', r.statusClass];
              const [aTone, aLabel] = ACC_BADGE[r.accountingStatus] ?? ['muted', humanize(r.accountingStatus)];
              return (
                <tr key={`${r.transactionId}-${i}`} className={`txn-row ${tone}`}>
                  <td className="mono">
                    {r.transactionId ? (
                      <Link to={`/lifecycle?ref=${encodeURIComponent(r.transactionId)}&executionId=${encodeURIComponent(executionId)}`}>{r.transactionId}</Link>
                    ) : (
                      '—'
                    )}
                  </td>
                  <td>{fmtDateTime(r.transactionDate)}</td>
                  <td>{(sel.kind === 'scheme' ? r.processor : r.scheme) ?? '—'}</td>
                  <td>{r.merchantName ?? '—'}</td>
                  <td className="mono">{r.rrn ?? '—'}</td>
                  <td className="num">{r.amount ? `${r.currency ?? ''} ${groupDigits(r.amount)}` : '—'}</td>
                  <td><span className={`badge ${tone}`} title={r.transactionStatus ?? ''}>{label}</span></td>
                  <td><span className={`badge ${aTone}`}>{aLabel}</span></td>
                </tr>
              );
            })}
            {!loading && data?.rows?.length === 0 && (
              <tr><td colSpan={8} className="muted">No transactions for this filter.</td></tr>
            )}
          </tbody>
        </table>
      </div>
      {total > PAGE && (
        <div className="pager">
          <button disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>‹ Prev</button>
          <span>{offset + 1}–{Math.min(total, offset + PAGE)} of {groupDigits(total)}</span>
          <button disabled={offset + PAGE >= total} onClick={() => setOffset(offset + PAGE)}>Next ›</button>
        </div>
      )}
    </Card>
  );
}

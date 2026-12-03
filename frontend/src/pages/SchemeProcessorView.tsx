import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { qs } from '../api';
import { Card, ErrorBox, useApi } from '../components';
import { fmtDateTime, groupDigits } from '../format';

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
  wrongProcessor?: boolean;
};

type Header = {
  available: boolean;
  message?: string;
  executionId?: string;
  accountingValidated?: boolean;
  accountingNote?: string;
};

type Overview = Header & {
  totals?: Group;
  currencies?: string[];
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

type Page = Header & { total?: number; rows?: Row[] };

// Categorical slots (validated reference palette), assigned in the configured scheme order – never cycled.
const SLOTS = ['#257de0', '#f47230', '#00b894', '#f2a600', '#ee7fac', '#008a17', '#6a4ce2', '#ec4647'];
const UNMAPPED = '#9aa1a9';
const PAGE = 50;

const money = (m?: Record<string, string>) =>
  m && Object.keys(m).length ? Object.entries(m).map(([c, v]) => `${c} ${groupDigits(v)}`).join(' · ') : '—';
const pct = (part: number, whole: number) => (whole ? `${((part / whole) * 100).toFixed(1)}%` : '—');

type Selection = { kind: 'scheme' | 'processor'; name: string } | null;
type Quick = '' | 'SUCCESS' | 'FAILED' | 'PENDING' | 'NOT_IN_ACCOUNTING';

/** Scheme-wise and processor-wise transactions of one execution, shown on the dashboard. */
export default function SchemeProcessorSection({ executionId }: { executionId: string }) {
  const [currency, setCurrency] = useState('');
  const [sel, setSel] = useState<Selection>(null);
  const { data, error } = useApi<Overview>(`/api/transaction-view/overview${qs({ executionId, currency })}`);

  const t = data?.totals;
  const schemes = data?.schemes ?? [];
  const colorOf = (name: string) => {
    const i = schemes.filter((s) => s.name !== 'Unmapped').findIndex((s) => s.name === name);
    return name === 'Unmapped' || i < 0 ? UNMAPPED : SLOTS[i % SLOTS.length];
  };
  const toggle = (s: NonNullable<Selection>) => setSel(sel && sel.kind === s.kind && sel.name === s.name ? null : s);

  const currencyTabs = (
    <div className="seg-toggle" role="group" aria-label="Currency">
      {['', ...(data?.currencies ?? [])].map((c) => (
        <button key={c || 'all'} className={currency === c ? 'on' : ''} onClick={() => setCurrency(c)}>{c || 'All currencies'}</button>
      ))}
    </div>
  );

  return (
    <Card title="Scheme & Processor Transactions" sub="click a scheme or processor to filter the transaction records" actions={currencyTabs}>
      <ErrorBox error={error} />
      {data && !data.available && <div className="banner">{data.message}</div>}
      {data?.accountingNote && <div className="banner">Accounting availability not validated – {data.accountingNote}</div>}

      {t && (
        <section className="grid kpis six" style={{ marginBottom: 14 }}>
          <Tile label="Total transactions" value={t.count} sub={currency ? `${currency} only` : 'all currencies'} />
          <Tile label="Total amount" text={money(t.amountByCurrency)} sub={`approved ${money(t.successAmountByCurrency)}`} />
          <Tile label="Approved" value={t.success} sub={pct(t.success, t.count)} tone="good" />
          <Tile label="Failed" value={t.failed} sub={pct(t.failed, t.count)} tone="bad" />
          <Tile label="Pending" value={t.pending} sub={pct(t.pending, t.count)} tone="warn" />
          <Tile
            label="Not in accounting"
            value={data?.accountingValidated ? t.notInAccounting : null}
            sub={data?.accountingValidated ? 'approved, accounting pending' : 'accounting not validated'}
            tone="acc"
          />
        </section>
      )}

      {t && (
        <div className="grid split-sp" style={{ marginBottom: 14 }}>
          <div className="sub-card">
            <h3>Scheme-wise</h3>
            {!data?.schemeConfigured ? (
              <div className="banner">{data?.schemeNote}</div>
            ) : (
              <div className="scheme-split">
                <Donut groups={schemes} total={t.count} colorOf={colorOf} onPick={(n) => toggle({ kind: 'scheme', name: n })} />
                <GroupTable groups={schemes} colorOf={colorOf} accountingValidated={!!data?.accountingValidated}
                            selected={sel?.kind === 'scheme' ? sel.name : null} onPick={(n) => toggle({ kind: 'scheme', name: n })} />
              </div>
            )}
          </div>
          <div className="sub-card">
            <h3>Processor-wise</h3>
            <div className="proc-list">
              {(data?.processors ?? []).map((p) => (
                <button
                  key={p.name}
                  className={`proc${p.wrongProcessor ? ' wrong' : ''}${sel?.kind === 'processor' && sel.name === p.name ? ' on' : ''}`}
                  onClick={() => toggle({ kind: 'processor', name: p.name })}
                >
                  <span className="proc-head">
                    <strong>
                      {p.name}
                      {p.wrongProcessor && <span className="badge bad" style={{ marginLeft: 8 }}>✕ Wrong processor – not in the configured list</span>}
                    </strong>
                    <span className="muted">{groupDigits(p.count)} transactions · {money(p.amountByCurrency)}</span>
                  </span>
                  <StatusBar g={p} />
                  <span className="proc-counts">
                    <span className="txt-good">✓ {groupDigits(p.success)} approved</span>
                    <span className="txt-bad">✕ {groupDigits(p.failed)} failed</span>
                    {p.pending > 0 && <span className="txt-warn">◐ {groupDigits(p.pending)} pending</span>}
                    {data?.accountingValidated && p.notInAccounting > 0 && (
                      <span className="txt-acc">● {groupDigits(p.notInAccounting)} not in accounting</span>
                    )}
                  </span>
                </button>
              ))}
            </div>
          </div>
        </div>
      )}

      {data?.executionId && (
        <TransactionRecords
          key={`${sel?.kind}:${sel?.name}:${currency}`}
          sel={sel}
          currency={currency}
          executionId={data.executionId}
          accountingValidated={!!data.accountingValidated}
          onClear={() => setSel(null)}
        />
      )}
    </Card>
  );
}

function Tile({ label, value, text, sub, tone }: { label: string; value?: number | null; text?: string; sub?: string; tone?: 'good' | 'bad' | 'warn' | 'acc' }) {
  return (
    <div className={`kpi${tone ? ' tone-' + tone : ''}`}>
      <div className="label">{label}</div>
      <div className="value" style={text ? { fontSize: 16 } : undefined}>{text ?? (value === null || value === undefined ? '—' : groupDigits(value))}</div>
      {sub && <div className="reason">{sub}</div>}
    </div>
  );
}

/** Approved / failed / pending split as one thin stacked bar with 2px gaps. */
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
    <svg viewBox="0 0 200 200" width="180" height="180" role="img" aria-label="Transactions by scheme">
      <g transform="rotate(-90 100 100)">
        {shown.map((g) => {
          const len = total ? (g.count / total) * c : 0;
          const seg = (
            <circle key={g.name} cx="100" cy="100" r={r} fill="none" stroke={colorOf(g.name)} strokeWidth="26"
                    strokeDasharray={`${Math.max(0, len - gap)} ${c}`} strokeDashoffset={-acc}
                    style={{ cursor: 'pointer' }} onClick={() => onPick(g.name)}>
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
            <th className="num">Approved</th>
            <th className="num">Failed</th>
            {accountingValidated && <th className="num wrap-th">Not in<br />accounting</th>}
            <th className="num">Amount</th>
          </tr>
        </thead>
        <tbody>
          {groups.map((g) => (
            <tr key={g.name} className={`clickable${selected === g.name ? ' sel' : ''}`} onClick={() => onPick(g.name)}>
              <td><span className="dot" style={{ background: colorOf(g.name) }} /> {g.name}</td>
              <td className="num">{groupDigits(g.count)}</td>
              <td className="num txt-good">{groupDigits(g.success)}</td>
              <td className="num txt-bad">{groupDigits(g.failed)}</td>
              {accountingValidated && <td className={`num${g.notInAccounting ? ' txt-acc' : ''}`}>{groupDigits(g.notInAccounting)}</td>}
              <td className="num">{money(g.amountByCurrency)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

const STATUS_BADGE: Record<string, [string, string]> = {
  SUCCESS: ['good', '✓ Approved'],
  FAILED: ['bad', '✕ Failed'],
  PENDING: ['warn', '◐ Pending'],
  UNCLASSIFIED: ['muted', 'Unclassified'],
};
const ACC_BADGE: Record<string, [string, string]> = {
  POSTED: ['good', '✓ In accounting'],
  NOT_IN_ACCOUNTING: ['acc', '● Not in accounting'],
  ACCOUNTING_MISMATCH: ['bad', '! Entry mismatch'],
  NOT_REQUIRED: ['muted', 'Not required'],
  NOT_VALIDATED: ['muted', 'Not validated'],
};

function TransactionRecords({ sel, currency, executionId, accountingValidated, onClear }: {
  sel: Selection; currency: string; executionId: string; accountingValidated: boolean; onClear: () => void;
}) {
  const [quick, setQuick] = useState<Quick>('');
  const [offset, setOffset] = useState(0);
  useEffect(() => setOffset(0), [quick]);
  const path = `/api/transaction-view/transactions${qs({
    executionId,
    scheme: sel?.kind === 'scheme' ? sel.name : undefined,
    processor: sel?.kind === 'processor' ? sel.name : undefined,
    currency,
    status: quick && quick !== 'NOT_IN_ACCOUNTING' ? quick : undefined,
    accounting: quick === 'NOT_IN_ACCOUNTING' ? 'NOT_IN_ACCOUNTING' : undefined,
    offset,
    limit: PAGE,
  })}`;
  const { data, error, loading } = useApi<Page>(path);
  const total = data?.total ?? 0;
  const quicks: [Quick, string][] = [
    ['', 'All'],
    ['SUCCESS', 'Approved'],
    ['FAILED', 'Failed'],
    ['PENDING', 'Pending'],
    ...(accountingValidated ? ([['NOT_IN_ACCOUNTING', 'Not in accounting']] as [Quick, string][]) : []),
  ];
  return (
    <div className="sub-card">
      <h3>
        <span>
          Transaction records{sel ? ` – ${sel.name}` : ''}{currency ? ` (${currency})` : ''}
          <span className="muted" style={{ fontWeight: 400, marginLeft: 8 }}>{groupDigits(total)} transactions</span>
        </span>
        {sel && <button onClick={onClear}>Show all</button>}
      </h3>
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
              <th>Scheme</th>
              <th>Processor</th>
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
              const [aTone, aLabel] = ACC_BADGE[r.accountingStatus] ?? ['muted', r.accountingStatus];
              return (
                <tr key={`${r.transactionId}-${i}`} className={`txn-row ${tone}`}>
                  <td className="mono">
                    {r.transactionId ? (
                      <Link to={`/lifecycle?ref=${encodeURIComponent(r.transactionId)}&executionId=${encodeURIComponent(executionId)}`}>{r.transactionId}</Link>
                    ) : '—'}
                  </td>
                  <td>{fmtDateTime(r.transactionDate)}</td>
                  <td>{r.scheme ?? '—'}</td>
                  <td>{r.processor ?? '—'}</td>
                  <td>{r.merchantName ?? '—'}</td>
                  <td className="mono">{r.rrn ?? '—'}</td>
                  <td className="num">{r.amount ? `${r.currency ?? ''} ${groupDigits(r.amount)}` : '—'}</td>
                  <td><span className={`badge ${tone}`} title={r.transactionStatus ?? ''}>{label}</span></td>
                  <td><span className={`badge ${aTone}`}>{aLabel}</span></td>
                </tr>
              );
            })}
            {!loading && data?.rows?.length === 0 && (
              <tr><td colSpan={9} className="muted">No transactions for this filter.</td></tr>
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
    </div>
  );
}

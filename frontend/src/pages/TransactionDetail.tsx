import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { txnBase } from '../txnLinks';
import { ErrorBox } from '../components';
import { groupDigits, istDate } from '../format';
import { AccountingBadge, type AccountingEntry } from './AccountingBadge';

type Txn = Record<string, string> & { accountingEntries?: AccountingEntry[] };
type Detail = {
  state: 'LOADING' | 'READY' | 'ERROR' | 'NOT_CONFIGURED';
  error?: string | null;
  message?: string;
  found?: boolean;
  txn?: Txn;
  lifecycle?: Txn[];
};

type SideCheck = { check: string; cands: string; other: string; result: 'MATCH' | 'MISMATCH' | 'NOT_COMPARED'; note?: string };
type Side = {
  state: 'READY' | 'ERROR' | 'NOT_CONFIGURED' | 'NOT_APPLICABLE'; message?: string | null;
  searched?: number; matches?: number; checks?: SideCheck[]; record?: Record<string, string | null> | null;
};
type Sources = { state: 'LOADING' | 'READY' | 'ERROR' | 'NOT_CONFIGURED'; found?: boolean; acq?: Side; switch?: Side };
const SIDE_RESULT: Record<SideCheck['result'], [string, string]> = {
  MATCH: ['good', '✓ Match'], MISMATCH: ['bad', '✕ Mismatch'], NOT_COMPARED: ['muted', '– Not compared'],
};

/** One source (acquiring or switch): its record found by RRN, compared field by field with the C&S record. */
function SideCard({ title, side, loading }: { title: string; side?: Side; loading: boolean }) {
  const checks = side?.checks ?? [];
  const bad = checks.filter((c) => c.result === 'MISMATCH').length;
  const head = loading || !side ? <span className="badge muted">Checking…</span>
    : side.state === 'NOT_APPLICABLE' ? <span className="badge muted">Not applicable</span>
    : side.state === 'NOT_CONFIGURED' ? <span className="badge warn">Not set up</span>
    : side.state === 'ERROR' ? <span className="badge bad">Not available</span>
    : !side.record ? <span className="badge bad">✕ Not found</span>
    : bad ? <span className="badge bad">✕ {bad} mismatch{bad > 1 ? 'es' : ''}</span>
    : <span className="badge good">✓ Matches C&amp;S</span>;
  return (
    <div className="td-acq">
      <div className="td-acq-head"><span>{title}</span> {head}</div>
      {side?.message && <p className="muted td-none">{side.message}</p>}
      {side?.record && (
        <>
          <table className="td-acc-table">
            <thead><tr><th>Check</th><th>C&amp;S</th><th>{title.split(' ')[0]}</th><th>Result</th></tr></thead>
            <tbody>
              {checks.map((c) => (
                <tr key={c.check} className={c.result === 'MISMATCH' ? 'bad-row' : ''}>
                  <td>{c.check}</td>
                  <td className="mono">{c.check === 'Time' ? dt(c.cands) : c.cands || '—'}</td>
                  <td className="mono">{c.check === 'Time' ? dt(c.other) : c.other || '—'}</td>
                  <td><span className={`badge ${SIDE_RESULT[c.result][0]}`}>{SIDE_RESULT[c.result][1]}</span>{c.note && <small className="muted"> {c.note}</small>}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <Pairs items={Object.entries(side.record).map(([k, v]) => [k, /T\d\d:/.test(v ?? '') ? dt(v ?? '') : v ?? ''] as [string, string])} />
          {(side.matches ?? 0) > 1 && <p className="muted td-none">{side.matches} records carry this RRN; the newest is compared.</p>}
        </>
      )}
    </div>
  );
}

/** Acquiring and switch validation of the transaction (switch: SMART_PAY only). */
function SourceValidation({ from, to, id }: { from: string; to: string; id: string }) {
  const [d, setD] = useState<Sources | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>();
  useEffect(() => {
    const load = () => get<Sources>(`/api/cands-api/transaction/acq${qs({ from, to, id })}`)
      .then((x) => { setD(x); if (x.state === 'LOADING') timer.current = setTimeout(load, 3000); })
      .catch((e) => setErr((e as Error).message));
    load();
    return () => clearTimeout(timer.current);
  }, [from, to, id]);
  const loading = !d || d.state === 'LOADING';
  return (
    <div className="td-sources">
      {err && <p className="muted td-none">{err}</p>}
      <SideCard title="Acquiring (Acq) validation" side={d?.acq} loading={loading} />
      <SideCard title="Switch validation" side={d?.switch} loading={loading} />
    </div>
  );
}

const dt = (v?: string) => {
  if (!v || v === '(missing)') return '';
  const [d, t] = v.split('T');
  return d.split('-').reverse().join('/') + (t ? ' ' + t.slice(0, 8) : '');
};
const amt = (v?: string, cur = 'INR') => (v == null || v === '' ? '' : `${cur === 'INR' ? '₹' : cur + ' '}${groupDigits(Number(v).toFixed(2))}`);

/** Label / value pairs; empty values are left out. */
function Pairs({ items }: { items: [string, string | undefined][] }) {
  const shown = items.filter(([, v]) => v != null && v !== '' && v !== '(missing)');
  if (!shown.length) return <p className="muted td-none">No values in the C&amp;S search data.</p>;
  return (
    <dl className="td-grid">
      {shown.map(([k, v]) => (
        <div key={k}><dt>{k}</dt><dd>{v}</dd></div>
      ))}
    </dl>
  );
}

/** C&S transaction details and life cycle, from the C&S search data of the chosen dates (read-only). */
export default function TransactionDetail() {
  const [params] = useSearchParams();
  const nav = useNavigate();
  const id = params.get('id') ?? '';
  const from = params.get('from') || istDate(0);
  const to = params.get('to') || from;
  const [data, setData] = useState<Detail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [step, setStep] = useState<1 | 2>(1);
  const [stage, setStage] = useState(0);
  const timer = useRef<ReturnType<typeof setTimeout>>();

  const load = () => {
    clearTimeout(timer.current);
    get<Detail>(`/api/cands-api/transaction${qs({ from, to, id })}`)
      .then((d) => {
        setData(d);
        setError(d.state === 'ERROR' ? d.error ?? 'Fetch failed' : null);
        if (d.state === 'LOADING') timer.current = setTimeout(load, 3000);
      })
      .catch((e) => setError((e as Error).message));
  };
  useEffect(() => {
    load();
    return () => clearTimeout(timer.current);
  }, [id, from, to]);

  const t = data?.txn;
  const cur = t?.currency || 'INR';
  const life = data?.lifecycle ?? [];
  const current = life[Math.min(stage, life.length - 1)] ?? t;

  return (
    <>
      <div className="td-top">
        <button type="button" className="td-back" aria-label="Back" onClick={() => (history.length > 1 ? nav(-1) : nav(txnBase()))}>←</button>
        <h1>Transaction Details</h1>
        <span className="muted mono td-id">{id}</span>
      </div>

      <ErrorBox error={error} />
      {data?.state === 'LOADING' && <div className="loading-bar"><i /></div>}
      {data?.state === 'READY' && data.found === false && (
        <p className="banner">This transaction is not in the C&amp;S data of {from === to ? from : `${from} → ${to}`}. Open it from a list that covers its date.</p>
      )}

      {t && (
        <div className="td-steps">
          <section className={`td-step ${step === 1 ? 'open' : 'done'}`}>
            <button type="button" className="td-step-head" onClick={() => setStep(1)}>
              <i>{step === 1 ? '✎' : '✓'}</i>Transaction Details
            </button>
            {step === 1 && (
              <div className="td-body">
                <Pairs items={[
                  ['Platform type', t.platformType], ['Scheme code', t.schemeCode], ['Transaction status', t.txnStatus],
                  ['Transaction code', t.transactionCode], ['Life cycle status', t.lifeCycleStatus], ['Settlement status', t.settlementStatus],
                  ['Sale date and time', dt(t.salesDateTime)], ['Txn amount', amt(t.amount, cur)], ['Net / payment amount', amt(t.netAmount, cur)],
                  ['RRN', t.rrn], ['ARN', t.arn], ['Authorization code', t.authCode], ['Invoice number', t.invoiceNumber],
                  ['Merchant name', t.merchantName], ['MID', t.merchantNumber], ['Terminal number', t.terminalNumber],
                  ['Payment mode', t.paymentMode], ['Payment method', t.paymentMethod], ['Source channel', t.sourceChannel],
                  ['File flag', t.fileFlag], ['Run number', t.runNumber], ['Input source id', t.inputSourceId], ['Bank name', t.bankName],
                  ['Payment release date & time', dt(t.paymentReleaseDate)], ['Payment release status', t.paymentReleaseStatusEnum],
                  ['Credit / debit to merchant', t.dbOrcrToMerchant], ['UTR', t.utr], ['Refund amount', amt(t.refundAmt, cur)],
                  ['Error code', t.errorCode], ['Error description', t.errorDescription], ['Transaction id', t.id],
                ]} />
                <div className="td-acc">
                  <span>Accounting</span> <AccountingBadge mark={t.accounting} entries={t.accountingEntries} />
                  {(t.accountingEntries ?? []).length > 0 && (
                    <table className="td-acc-table">
                      <thead><tr><th>Description</th><th>Side</th><th className="num">Amount</th><th>Posted</th></tr></thead>
                      <tbody>
                        {(t.accountingEntries ?? []).map((e, i) => (
                          <tr key={i}>
                            <td>{e.description}</td><td>{e.side === 'DEBIT' ? 'DR' : e.side === 'CREDIT' ? 'CR' : e.side}</td>
                            <td className="num">{amt(e.amount ?? '', e.currency ?? cur)}</td>
                            <td>{e.postedAt ? new Date(e.postedAt).toLocaleString('en-GB', { timeZone: 'Asia/Kolkata' }) : ''}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  )}
                  {t.rrn && <Link className="td-link" to={`/accounting-ledger?${new URLSearchParams({ from, to, q: t.rrn })}`}>Open in General Ledger ›</Link>}
                </div>
                <SourceValidation from={from} to={to} id={id} />
                <button type="button" className="ae-btn td-next" onClick={() => setStep(2)}>Transaction Life Cycle ›</button>
              </div>
            )}
          </section>

          <section className={`td-step ${step === 2 ? 'open' : ''}`}>
            <button type="button" className="td-step-head" onClick={() => setStep(2)}>
              <i>{step === 2 ? '✎' : '2'}</i>Transaction Life Cycle
            </button>
            {step === 2 && (
              <div className="td-body">
                <ol className="td-flow">
                  {[
                    ...life.map((r) => [r.lifeCycleStatus && r.lifeCycleStatus !== '(missing)' ? r.lifeCycleStatus : 'Record', dt(r.salesDateTime), 'done']),
                    ['Settlement', t.settlementStatus ?? '', t.settlementStatus === 'SETTLED' ? 'done' : 'wait'],
                    ['Payment', [t.paymentReleaseStatusEnum, dt(t.paymentReleaseDate)].filter(Boolean).join(' · '), t.paymentReleaseStatusEnum === 'COMPLETED' ? 'done' : 'wait'],
                    ['Accounting', t.accounting === 'IN' ? 'posted' : t.accounting === 'NOT_IN' ? 'not posted' : 'checking', t.accounting === 'IN' ? 'done' : t.accounting === 'NOT_IN' ? 'bad' : 'wait'],
                  ].map(([name, sub, st], i) => (
                    <li key={i} className={st}><b>{name}</b><small>{sub || '—'}</small></li>
                  ))}
                </ol>

                <nav className="td-tabs">
                  {life.map((r, i) => (
                    <button key={r.id + i} type="button" className={i === stage ? 'on' : ''} onClick={() => setStage(i)}>
                      {r.lifeCycleStatus && r.lifeCycleStatus !== '(missing)' ? r.lifeCycleStatus : 'RECORD'}
                    </button>
                  ))}
                </nav>
                {current && (
                  <>
                    <Pairs items={[
                      ['Date time, transaction', dt(current.salesDateTime)], ['Transaction status', current.txnStatus],
                      ['Transaction code', current.transactionCode], ['Payment mode', current.paymentMode], ['Terminal ID', current.terminalNumber],
                      ['RRN', current.rrn], ['ARN', current.arn], ['Source channel', current.sourceChannel], ['Transaction id', current.id],
                    ]} />
                    <h4 className="td-sec">Settlement</h4>
                    <Pairs items={[
                      ['Transaction amount', amt(current.amount, current.currency || cur)], ['Authorization code', current.authCode],
                      ['Settlement currency', current.currencyCodeTxn], ['Settlement status', current.settlementStatus],
                      ['Net amount', amt(current.netAmount, cur)], ['Refund amount', amt(current.refundAmt, cur)],
                    ]} />
                    <h4 className="td-sec">Billing</h4>
                    <Pairs items={[
                      ['Payment release date & time', dt(current.paymentReleaseDate)], ['Payment release status', current.paymentReleaseStatusEnum],
                      ['Credit / debit to merchant', current.dbOrcrToMerchant], ['UTR', current.utr], ['Bank name', current.bankName],
                    ]} />
                    <h4 className="td-sec">Fee data</h4>
                    <Pairs items={[
                      ['MDR amount', amt(current.calculatedMdrAmt, cur)], ['GST amount', amt(current.calculatedGstAmt, cur)],
                      ['Fee', current.fee], ['Settlement fee', current.settlementFee], ['CGST', current.cgst], ['SGST', current.sgst],
                      ['IGST', current.igst], ['Discount', current.discount], ['Aggregator share', current.calculatedAggregatorShare],
                    ]} />
                  </>
                )}
                <p className="muted td-note">
                  Life cycle = the C&amp;S records of these dates with the same RRN ({life.length} found), then settlement, payment and accounting.
                  Card-network details (MCC, POS entry mode, terminal capability, originator / destination institution) are not in the C&amp;S search
                  data, and card BIN / last 4 digits are never kept.
                </p>
              </div>
            )}
          </section>
        </div>
      )}
    </>
  );
}

import { useEffect, useMemo, useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { get, qs } from '../api';
import { Bars, Bool, Card, Empty, ErrorBox, Issues, Kpi, Status, useApi } from '../components';
import { fmtDateTime, groupDigits, humanize } from '../format';
import { Execution, ExecutionSummary, ModuleRun, moduleLabel } from '../types';

/** Resolves ?executionId or falls back to the latest execution. */
export function useExecution() {
  const [params] = useSearchParams();
  const wanted = params.get('executionId');
  const [id, setId] = useState<string | null>(wanted);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    if (wanted) return setId(wanted);
    get<ExecutionSummary[]>('/api/executions?limit=1')
      .then((l) => setId(l[0]?.id ?? ''))
      .catch((e) => setError(e.message));
  }, [wanted]);
  const exec = useApi<Execution>(id ? `/api/executions/${id}` : null, [id]);
  return { id, exec: exec.data, error: error || exec.error };
}

const INVENTORY = ['REPORTS', 'INCOMING_FILES', 'OUTGOING_FILES'];
const RECON = ['RECONCILIATION', 'AUTH_CLEARING', 'SETTLEMENT', 'OUTGOING_FILE_DATA'];

export default function ModulePage() {
  const { name = '' } = useParams();
  const { id, exec, error } = useExecution();
  const run = exec?.modules.find((m) => m.module === name);

  return (
    <>
      <div className="topbar">
        <h1>{moduleLabel(name)}</h1>
        {exec && <span className="muted">Execution {exec.id} · business date {exec.businessDate}</span>}
      </div>
      <ErrorBox error={error} />
      {id === '' && <div className="card">No execution has been run yet.</div>}
      {exec && !run && <div className="card">This module was not part of execution {exec.id}.</div>}
      {exec && run && (
        <>
          {(name === 'OUTGOING_FILES' || name === 'INCOMING_FILES') && (
            <div className="card sf-live">
              Live check from the C&amp;S API: see <Link to={`/scheme-files${name === 'INCOMING_FILES' ? '?dir=INCOMING' : ''}`}>Scheme Files ›</Link>
              {' '}for the files C&amp;S generated each day, checked against the daily outgoing plan.
            </div>
          )}
          {name === 'REPORTS' && (
            <div className="card sf-live">
              Live check from the C&amp;S API: see <Link to="/reports">Reports ›</Link>
            </div>
          )}
          {name === 'UPI_BDF' && (
            <div className="card sf-live">
              Live check from the C&amp;S API: see <Link to="/upi-summary-bdf">UPI Processing Summary BDF ›</Link>
            </div>
          )}
          <RunSummary run={run} executionId={exec.id} />
          {INVENTORY.includes(name) && <InventoryView run={run} />}
          {name === 'JOURNAL_VOUCHER' && <JournalVoucherView run={run} />}
          {name === 'UPI_BDF' && <BdfView run={run} />}
          {name === 'ACCOUNTING' && <AccountingView run={run} executionId={exec.id} />}
          {RECON.includes(name) && <ReconView run={run} executionId={exec.id} />}
          {name === 'TRANSACTION' && <TransactionView run={run} />}
          <RulesTable run={run} />
        </>
      )}
    </>
  );
}

function RunSummary({ run, executionId }: { run: ModuleRun; executionId: string }) {
  return (
    <Card
      title="Run summary"
      sub={`${fmtDateTime(run.startedAt)} · sources: ${run.sourceCollections.join(', ') || '—'}`}
      actions={<Status value={run.status} />}
    >
      <div className="grid kpis">
        <Kpi label="Fetched" kpi={{ value: run.fetched }} />
        <Kpi label="Processed" kpi={{ value: run.processed }} />
        <Kpi label="Skipped" kpi={{ value: run.skipped }} />
        <Kpi label="Records passed" kpi={{ value: run.recordsPassed }} />
        <Kpi label="Records failed" kpi={{ value: run.recordsFailed }} alertWhenPositive />
        <Kpi label="Not fully validated" kpi={{ value: run.recordsNotFullyValidated }} alertWhenPositive />
        <div className="kpi">
          <div className="label">Exceptions</div>
          <div className="value">
            <Link to={`/exceptions?executionId=${executionId}&module=${run.module}`}>{groupDigits(run.exceptionsRaised)}</Link>
          </div>
        </div>
      </div>
      {Object.keys(run.skipReasons).length > 0 && (
        <p className="muted">Skip reasons: {Object.entries(run.skipReasons).map(([r, n]) => `${r} (${n})`).join(' · ')}</p>
      )}
      {run.blockingIssues.length > 0 && (
        <div className="error">
          <b>Why this module is not complete:</b>
          <ul>{run.blockingIssues.map((b) => <li key={b}>{b}</li>)}</ul>
        </div>
      )}
      {run.notes.map((n) => <p key={n} className="muted">{n}</p>)}
    </Card>
  );
}

function RulesTable({ run }: { run: ModuleRun }) {
  const outcomes = ['PASS', 'FAIL', 'NOT_CONFIGURED', 'NEEDS_CLARIFICATION', 'NOT_APPLICABLE', 'ERROR'];
  const rules = Object.values(run.rules);
  return (
    <Card title="Validation rules" sub={`${rules.length} rules evaluated`}>
      {rules.length === 0 ? <Empty>No rule was evaluated.</Empty> : (
        <div className="table-scroll">
          <table>
            <thead>
              <tr><th>Rule</th>{outcomes.map((o) => <th className="num" key={o}>{humanize(o)}</th>)}<th>Result</th></tr>
            </thead>
            <tbody>
              {rules.map((r) => {
                const c = r.counts;
                const result = c.FAIL || c.ERROR ? 'FAIL' : c.NOT_CONFIGURED || c.NEEDS_CLARIFICATION ? 'NOT_CONFIGURED' : c.PASS ? 'PASS' : 'NOT_APPLICABLE';
                return (
                  <tr key={r.ruleId}>
                    <td className="mono">{r.ruleId}</td>
                    {outcomes.map((o) => <td className="num" key={o}>{c[o] ? groupDigits(c[o]) : ''}</td>)}
                    <td><Status value={result} /></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}

// ------------------------------------------------------------------------------------------------ files & reports

type InvRow = Record<string, any>; // eslint-disable-line @typescript-eslint/no-explicit-any

function InventoryView({ run }: { run: ModuleRun }) {
  const [tab, setTab] = useState('All');
  const rows: InvRow[] = run.metrics.rows ?? [];
  const totals: Record<string, number> = run.metrics.totals ?? {};
  const tabs: Record<string, (r: InvRow) => boolean> = {
    All: () => true,
    Failed: (r) => r.failed === true || (r.issues?.length ?? 0) > 0,
    Missing: (r) => r.expected && !r.generated,
    Delayed: (r) => (r.issues ?? []).some((i: string) => i.startsWith('INV-DELAYED')),
    'Processing failures': (r) => !!r.errorMessage || (r.issues ?? []).some((i: string) => i.startsWith('INV-STATUS')),
    Regenerated: (r) => (r.regenerations ?? 0) > 0,
    Unexpected: (r) => r.expected === false,
  };
  const shown = rows.filter(tabs[tab]);
  return (
    <>
      <Card title="Inventory totals">
        <div className="grid kpis">
          {Object.entries(totals).map(([k, v]) => (
            <Kpi key={k} label={humanize(k)} kpi={{ value: v }} alertWhenPositive={['missing', 'failed', 'duplicate', 'delayed', 'unexpected'].includes(k)} />
          ))}
        </div>
      </Card>
      <Card title="Expected vs actual" sub="schedule, generation, processing">
        <div className="tabs" role="tablist">
          {Object.keys(tabs).map((t) => (
            <button key={t} role="tab" aria-selected={tab === t} className={tab === t ? 'on' : ''} onClick={() => setTab(t)}>
              {t} ({rows.filter(tabs[t]).length})
            </button>
          ))}
        </div>
        {shown.length === 0 ? <Empty>Nothing in this view.</Empty> : (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th>Expected item</th><th>File name</th><th>Generated</th><th>Generation time</th><th>Schedule</th>
                  <th>File status</th><th>File flag</th><th className="num">Records</th><th>Error</th><th>Validation</th>
                </tr>
              </thead>
              <tbody>
                {shown.map((r, i) => (
                  <tr key={i}>
                    <td>{r.name ?? <span className="muted">not expected</span>}{r.regenerations ? <div className="muted">regenerated {r.regenerations}×</div> : null}</td>
                    <td className="mono wrap">{r.actualFileName ?? '—'}</td>
                    <td><Bool value={r.generated} /></td>
                    <td>{fmtDateTime(r.generationTime)}</td>
                    <td className="muted" style={{ fontSize: 12 }}>
                      {r.schedule ? `${r.schedule.expectedOn} by ${r.schedule.cutoffTime}` : '—'}
                    </td>
                    <td>{r.fileStatus ?? '—'}</td>
                    <td>{r.fileFlag ?? '—'}</td>
                    <td className="num">{groupDigits(r.recordCount)}</td>
                    <td style={{ color: 'var(--bad)', fontSize: 12 }}>{r.errorMessage ?? ''}</td>
                    <td><Issues items={r.issues} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
      {(run.metrics.files ?? []).length > 0 && (
        <Card title="Every file – file-level checks" sub="name timestamp, flag vs name, companion files (all runs, not only the latest)">
          <IssueTabs
            rows={run.metrics.files as InvRow[]}
            head={<tr><th>File name</th><th>Generation time</th><th>File status</th><th>File flag</th><th>Validation</th></tr>}
            render={(f, i) => (
              <tr key={i}>
                <td className="mono wrap">{f.fileName}</td>
                <td>{fmtDateTime(f.generationTime)}</td>
                <td>{f.fileStatus ?? '—'}</td>
                <td>{f.fileFlag ?? '—'}</td>
                <td><Issues items={f.issues} /></td>
              </tr>
            )}
          />
        </Card>
      )}
    </>
  );
}

// ------------------------------------------------------------------------------------------------ utilities

function Coverage({ c }: { c?: Record<string, unknown> }) {
  if (!c) return null;
  return (
    <p className="muted">
      Coverage of source files: {c.status ? String(c.status) : `${c.covered ?? 0} of ${c.sourceFiles ?? 0} covered, ${c.missing ?? 0} missing (${c.sourceCategory})`}
    </p>
  );
}

function IssueTabs<T extends { issues?: string[] }>({ rows, render, head }: { rows: T[]; head: JSX.Element; render: (r: T, i: number) => JSX.Element }) {
  const [onlyIssues, setOnlyIssues] = useState(false);
  const shown = onlyIssues ? rows.filter((r) => (r.issues?.length ?? 0) > 0) : rows;
  return (
    <>
      <div className="tabs" role="tablist">
        <button className={!onlyIssues ? 'on' : ''} onClick={() => setOnlyIssues(false)}>All ({rows.length})</button>
        <button className={onlyIssues ? 'on' : ''} onClick={() => setOnlyIssues(true)}>
          With issues ({rows.filter((r) => (r.issues?.length ?? 0) > 0).length})
        </button>
      </div>
      <div className="table-scroll">
        <table>
          <thead>{head}</thead>
          <tbody>{shown.map(render)}</tbody>
        </table>
      </div>
    </>
  );
}

function JournalVoucherView({ run }: { run: ModuleRun }) {
  const rows: InvRow[] = run.metrics.rows ?? [];
  return (
    <Card title="Journal vouchers" sub="one JV per processed scheme file">
      <div className="grid kpis">
        {Object.entries(run.metrics.totals ?? {}).map(([k, v]) => (
          <Kpi key={k} label={humanize(k)} kpi={{ value: v }} alertWhenPositive={k.startsWith('not')} />
        ))}
      </div>
      <Coverage c={run.metrics.coverage} />
      <IssueTabs
        rows={rows}
        head={<tr><th>JV name</th><th>File name</th><th>Date</th><th>Scheme</th><th>Status</th><th>File flag</th><th>Validation</th></tr>}
        render={(r, i) => (
          <tr key={i}>
            <td className="mono">{r.jvName ?? '—'}</td>
            <td className="mono wrap">{r.fileName}</td>
            <td>{fmtDateTime(r.date)}</td>
            <td>{r.scheme}</td>
            <td>{r.status}</td>
            <td>{r.fileFlag}</td>
            <td><Issues items={r.issues} /></td>
          </tr>
        )}
      />
    </Card>
  );
}

function BdfView({ run }: { run: ModuleRun }) {
  const rows: InvRow[] = run.metrics.rows ?? [];
  return (
    <Card title="UPI Processing Summary BDF">
      <div className="grid kpis">
        {Object.entries(run.metrics.totals ?? {}).map(([k, v]) => (
          <Kpi key={k} label={humanize(k)} kpi={{ value: v }} alertWhenPositive={k === 'bdfNotGenerated'} />
        ))}
      </div>
      <Coverage c={run.metrics.coverage} />
      <IssueTabs
        rows={rows}
        head={<tr><th>File name</th><th>File date</th><th>Processed date time</th><th>BDF generated</th><th>Validation</th></tr>}
        render={(r, i) => (
          <tr key={i}>
            <td className="mono wrap">{r.fileName}</td>
            <td>{r.fileDate}</td>
            <td>{fmtDateTime(r.processedAt)}</td>
            <td><Bool value={r.bdfGenerated} /></td>
            <td><Issues items={r.issues} /></td>
          </tr>
        )}
      />
    </Card>
  );
}

// ------------------------------------------------------------------------------------------------ accounting

type Statement = {
  ledger: string;
  openingBalance: string | null;
  rows: { description: string; debitCount: number; debitAmount: string; creditCount: number; creditAmount: string; balance: string | null }[];
  computedClosing: string | null;
  storedClosing: string | null;
};

function AccountingView({ run, executionId }: { run: ModuleRun; executionId: string }) {
  const statements: Statement[] = run.metrics.ledgerStatements ?? [];
  const [ledger, setLedger] = useState<string>('');
  const current = statements.find((s) => s.ledger === ledger) ?? statements[0];
  const gl: { ledger: string; debit: string; credit: string; balance: string }[] = run.metrics.generalLedger ?? [];
  const totals = run.metrics.generalLedgerTotals ?? {};
  const results = useApi<any[]>(`/api/executions/${executionId}/accounting-results${qs({ defect: 'true', limit: 50 })}`); // eslint-disable-line @typescript-eslint/no-explicit-any

  return (
    <>
      <Card title="Accounting entry – ledger statement" sub="recomputed from the entries read; balances DR / CR">
        {statements.length === 0 ? <Empty>No accounting entries for this business date.</Empty> : (
          <>
            <div className="filters">
              <label>
                Ledger name
                <select value={current?.ledger} onChange={(e) => setLedger(e.target.value)}>
                  {statements.map((s) => <option key={s.ledger}>{s.ledger}</option>)}
                </select>
              </label>
            </div>
            <table>
              <thead>
                <tr><th>Description</th><th className="num">Debit count</th><th className="num">Debit amount</th>
                  <th className="num">Credit count</th><th className="num">Credit amount</th><th className="num">Balance</th></tr>
              </thead>
              <tbody>
                <tr><td>Opening balance</td><td /><td /><td /><td />
                  <td className="num">{current?.openingBalance ? groupDigits(current.openingBalance) : <span className="muted">not stored</span>}</td></tr>
                {current?.rows.map((r) => (
                  <tr key={r.description}>
                    <td>{r.description}</td>
                    <td className="num">{r.debitCount || '-'}</td>
                    <td className="num">{r.debitCount ? groupDigits(r.debitAmount) : '-'}</td>
                    <td className="num">{r.creditCount || '-'}</td>
                    <td className="num">{r.creditCount ? groupDigits(r.creditAmount) : '-'}</td>
                    <td className="num">{groupDigits(r.balance)}</td>
                  </tr>
                ))}
                <tr className="total">
                  <td colSpan={5}>Closing balance (computed) · stored: {current?.storedClosing ? groupDigits(current.storedClosing) : '—'}</td>
                  <td className="num">{groupDigits(current?.computedClosing)}</td>
                </tr>
              </tbody>
            </table>
          </>
        )}
      </Card>
      <Card title="General ledger" sub="debit / credit per ledger" actions={totals.balanced === undefined ? null : <Status value={totals.balanced ? 'PASS' : 'FAIL'} />}>
        <table>
          <thead><tr><th>Ledger</th><th className="num">Debit</th><th className="num">Credit</th><th className="num">Balance</th></tr></thead>
          <tbody>
            {gl.map((r) => (
              <tr key={r.ledger}><td>{r.ledger}</td><td className="num">{groupDigits(r.debit)}</td><td className="num">{groupDigits(r.credit)}</td><td className="num">{groupDigits(r.balance)}</td></tr>
            ))}
            <tr className="total">
              <td>Total · {totals.entries} entries</td><td className="num">{groupDigits(totals.totalDebit)}</td>
              <td className="num">{groupDigits(totals.totalCredit)}</td><td className="num">Difference {groupDigits(totals.difference)}</td>
            </tr>
          </tbody>
        </table>
      </Card>
      <Card title="Expected vs actual accounting" sub="transactions with a defect (first 50)">
        <ErrorBox error={results.error} />
        {(results.data ?? []).length === 0 ? <Empty>No defective transactions.</Empty> : (
          <div className="table-scroll">
            <table>
              <thead><tr><th>Transaction</th><th>Expected (TT / Dr / Cr / amount)</th><th>Actual entries</th></tr></thead>
              <tbody>
                {(results.data ?? []).map((r) => (
                  <tr key={r.transactionId}>
                    <td className="mono"><Link to={`/lifecycle?ref=${r.transactionId}&executionId=${executionId}`}>{r.transactionId}</Link></td>
                    <td className="mono" style={{ fontSize: 12 }}>{(r.expected ?? []).map((e: any) => `${e.ttCode} / ${e.debitLedger} / ${e.creditLedger} / ${e.amount}`).join('\n') || '—'}</td>
                    <td className="mono" style={{ fontSize: 12 }}>
                      {(r.actual ?? []).map((a: any) => `${a.ttCode} / ${a.debitLedger} / ${a.creditLedger} / ${a.debitAmount}-${a.creditAmount} / ${a.accountingStatus}`).join('\n') || 'none'}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}

// ------------------------------------------------------------------------------------------------ reconciliation

function ReconView({ run, executionId }: { run: ModuleRun; executionId: string }) {
  const pairs: Record<string, any> = run.metrics.pairs ?? {}; // eslint-disable-line @typescript-eslint/no-explicit-any
  const [code, setCode] = useState('');
  const matches = useApi<any[]>(code ? `/api/executions/${executionId}/match-results${qs({ code, limit: 200 })}` : null, [code]); // eslint-disable-line @typescript-eslint/no-explicit-any
  const fileRows: InvRow[] = run.metrics.fileControl?.files ?? [];
  const relevant = useMemo(
    () => (matches.data ?? []).filter((m) => m.module === run.module),
    [matches.data, run.module],
  );
  return (
    <>
      {Object.entries(pairs).map(([name, p]) => (
        <Card key={name} title={name} sub={p.description}>
          {p.status ? <Status value={p.status} /> : (
            <>
              <p className="muted">{p.left} ({groupDigits(p.leftCount)}) ↔ {p.right} ({groupDigits(p.rightCount)})</p>
              <Bars data={Object.fromEntries(Object.entries(p.counts ?? {}).filter(([, v]) => (v as number) > 0)) as Record<string, number>} unit="records" />
              <div className="filters" style={{ marginTop: 10 }}>
                {Object.entries(p.counts ?? {}).filter(([k, v]) => k !== 'MATCHED' && (v as number) > 0).map(([k]) => (
                  <button key={k} className={code === k ? 'primary' : ''} onClick={() => setCode(code === k ? '' : k)}>Show {humanize(k)}</button>
                ))}
              </div>
            </>
          )}
        </Card>
      ))}
      {code && (
        <Card title={`Match results – ${humanize(code)}`}>
          <ErrorBox error={matches.error} />
          <table>
            <thead><tr><th>Pair</th><th>Key</th><th>Transaction</th><th className="num">Left amount</th><th className="num">Right amount</th><th>Reason</th></tr></thead>
            <tbody>
              {relevant.map((m, i) => (
                <tr key={i}>
                  <td>{m.pair}</td><td className="mono">{m.key}</td>
                  <td className="mono">{m.transactionRef ? <Link to={`/lifecycle?ref=${m.transactionRef}&executionId=${executionId}`}>{m.transactionRef}</Link> : '—'}</td>
                  <td className="num">{groupDigits(m.leftAmount)}</td><td className="num">{groupDigits(m.rightAmount)}</td>
                  <td className="muted">{m.reason ?? ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}
      {run.module === 'OUTGOING_FILE_DATA' && (
        <Card title="Outgoing file control totals" sub="records written vs the file's declared count / control amount">
          {run.metrics.fileControl?.status && <Status value={run.metrics.fileControl.status} />}
          {fileRows.length > 0 && (
            <table>
              <thead><tr><th>File</th><th className="num">Declared records</th><th className="num">Records in data</th>
                <th className="num">Declared amount</th><th className="num">Amount in data</th><th>Validation</th></tr></thead>
              <tbody>
                {fileRows.map((f) => (
                  <tr key={f.fileName}>
                    <td className="mono">{f.fileName}</td><td className="num">{groupDigits(f.declaredRecordCount)}</td>
                    <td className="num">{groupDigits(f.recordsInData)}</td><td className="num">{groupDigits(f.declaredAmount)}</td>
                    <td className="num">{groupDigits(f.amountInData)}</td><td><Issues items={f.issues} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </Card>
      )}
    </>
  );
}

// ------------------------------------------------------------------------------------------------ transactions

function TransactionView({ run }: { run: ModuleRun }) {
  const cat = run.metrics.byCategory as Record<string, { count: number }> | undefined;
  const status = run.metrics.statusClasses as Record<string, number> | undefined;
  const amounts = run.metrics.totalAmountByCurrency as Record<string, string> | undefined;
  return (
    <div className="grid two">
      <Card title="By transaction category">
        <Bars data={cat ? Object.fromEntries(Object.entries(cat).map(([k, v]) => [k, v.count])) : null} unit="transactions" />
      </Card>
      <Card title="By status class"><Bars data={status} unit="transactions" /></Card>
      <Card title="Total amount by currency" sub="Java total, cross-checked with a MongoDB aggregation (TXN-TOTALS)">
        <table>
          <tbody>{Object.entries(amounts ?? {}).map(([c, v]) => <tr key={c}><td>{c}</td><td className="num">{groupDigits(v)}</td></tr>)}</tbody>
        </table>
      </Card>
    </div>
  );
}

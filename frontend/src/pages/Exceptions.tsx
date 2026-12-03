import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { download, get, qs, send } from '../api';
import { canRun, useMe } from '../App';
import { Card, ErrorBox, Status, useApi } from '../components';
import { fmtDateTime, groupDigits } from '../format';
import { ExceptionRow, MODULES, moduleLabel } from '../types';

type Page = { total: number; page: number; size: number; items: ExceptionRow[] };
const SEVERITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'];
const STATUSES = ['OPEN', 'ACKNOWLEDGED', 'RESOLVED', 'FALSE_POSITIVE'];

export default function Exceptions() {
  const me = useMe();
  const [params, setParams] = useSearchParams();
  const f = Object.fromEntries(params.entries());
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<ExceptionRow | null>(null);
  const [err, setErr] = useState<string | null>(null);
  useEffect(() => setPage(0), [params]);
  const filter = { ...f, page, size: 50 };
  const { data, error, reload } = useApi<Page>(`/api/exceptions${qs(filter)}`, [params.toString(), page]);

  const set = (k: string, v: string) => {
    const next = new URLSearchParams(params);
    if (v) next.set(k, v); else next.delete(k);
    setParams(next);
  };
  const exportAs = (format: 'csv' | 'xlsx') =>
    download(`/api/exceptions/export${qs({ ...f, format })}`, `exceptions.${format}`).catch((e) => setErr(e.message));

  return (
    <>
      <div className="topbar">
        <h1>Exceptions</h1>
        {canRun(me) && (
          <span style={{ display: 'flex', gap: 8 }}>
            <button onClick={() => exportAs('csv')}>Export CSV</button>
            <button onClick={() => exportAs('xlsx')}>Export Excel</button>
          </span>
        )}
      </div>
      <Card title="Filters">
        <div className="filters">
          <label>Execution<input value={f.executionId ?? ''} onChange={(e) => set('executionId', e.target.value)} placeholder="latest if empty" /></label>
          <label>Module
            <select value={f.module ?? ''} onChange={(e) => set('module', e.target.value)}>
              <option value="">All</option>{MODULES.map((m) => <option key={m.key} value={m.key}>{m.label}</option>)}
            </select>
          </label>
          <label>Severity
            <select value={f.severity ?? ''} onChange={(e) => set('severity', e.target.value)}>
              <option value="">All</option>{SEVERITIES.map((s) => <option key={s}>{s}</option>)}
            </select>
          </label>
          <label>Status
            <select value={f.status ?? ''} onChange={(e) => set('status', e.target.value)}>
              <option value="">All</option>{STATUSES.map((s) => <option key={s}>{s}</option>)}
            </select>
          </label>
          <label>Rule<input value={f.ruleId ?? ''} onChange={(e) => set('ruleId', e.target.value)} /></label>
          <label>Transaction<input value={f.transactionId ?? ''} onChange={(e) => set('transactionId', e.target.value)} /></label>
          <label>Processor<input value={f.processor ?? ''} onChange={(e) => set('processor', e.target.value)} /></label>
          <label>From<input type="date" value={f.from ?? ''} onChange={(e) => set('from', e.target.value)} /></label>
          <label>To<input type="date" value={f.to ?? ''} onChange={(e) => set('to', e.target.value)} /></label>
          <button onClick={() => setParams(new URLSearchParams())}>Clear</button>
        </div>
      </Card>
      <ErrorBox error={error || err} />
      <Card title={`${groupDigits(data?.total ?? 0)} exceptions`}>
        <div className="table-scroll">
          <table>
            <thead>
              <tr><th>Severity</th><th>Module</th><th>Rule</th><th>Reference</th><th>Field</th><th>Expected</th><th>Actual</th><th>Reason</th><th>Status</th><th /></tr>
            </thead>
            <tbody>
              {data?.items.map((e) => (
                <tr key={e.id}>
                  <td><Status value={e.severity} /></td>
                  <td>{moduleLabel(e.module)}</td>
                  <td className="mono">{e.ruleId}</td>
                  <td className="mono">
                    {e.transactionId ? <Link to={`/lifecycle?ref=${e.transactionId}&executionId=${e.executionId}`}>{e.transactionId}</Link>
                      : String((e.evidence as Record<string, unknown> | null)?.fileName ?? (e.evidence as Record<string, unknown> | null)?.ledger ?? '—')}
                  </td>
                  <td className="mono">{e.field ?? ''}</td>
                  <td className="wrap" style={{ maxWidth: 200 }}>{e.expectedValue ?? ''}</td>
                  <td className="wrap" style={{ maxWidth: 200 }}>{e.actualValue ?? ''}</td>
                  <td style={{ maxWidth: 320 }}>{e.failureReason}</td>
                  <td>{e.status}</td>
                  <td><button className="link" onClick={() => setSelected(e)}>Details</button></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <div className="pager">
          <button disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
          <span>Page {page + 1} of {Math.max(1, Math.ceil((data?.total ?? 0) / 50))}</span>
          <button disabled={(page + 1) * 50 >= (data?.total ?? 0)} onClick={() => setPage(page + 1)}>Next</button>
        </div>
      </Card>
      {selected && <Detail e={selected} onClose={() => setSelected(null)} onChanged={reload} canEdit={canRun(me)} />}
    </>
  );
}

function Detail({ e, onClose, onChanged, canEdit }: { e: ExceptionRow; onClose: () => void; onChanged: () => void; canEdit: boolean }) {
  const [status, setStatus] = useState(e.status);
  const [comment, setComment] = useState(e.statusComment ?? '');
  const [bug, setBug] = useState<Record<string, unknown> | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const save = () =>
    send('PATCH', `/api/exceptions/${e.id}`, { status, comment }).then(onChanged).catch((x) => setErr(x.message));
  const bugReport = () => get<Record<string, unknown>>(`/api/qa-assist/bug-report/${e.id}`).then(setBug).catch((x) => setErr(x.message));
  return (
    <Card title={`Exception ${e.ruleId}`} sub={`${moduleLabel(e.module)} · detected ${fmtDateTime(e.detectedAt)}`} actions={<button onClick={onClose}>Close</button>}>
      <ErrorBox error={err} />
      <p>{e.failureReason}</p>
      <p className="muted">
        Source: {e.collection ?? '—'} / {e.documentId ?? '—'} {e.ruleSource ? `· rule source: ${e.ruleSource}` : ''}
      </p>
      <pre className="box">{JSON.stringify(e.evidence ?? {}, null, 2)}</pre>
      {canEdit && (
        <div className="filters">
          <label>Status<select value={status} onChange={(x) => setStatus(x.target.value)}>{STATUSES.map((s) => <option key={s}>{s}</option>)}</select></label>
          <label style={{ flex: 1 }}>Comment<input value={comment} onChange={(x) => setComment(x.target.value)} /></label>
          <button className="primary" onClick={save}>Save</button>
          <button onClick={bugReport}>Generate bug report</button>
        </div>
      )}
      {bug && (
        <>
          <h3 style={{ fontSize: 14 }}>Structured bug report</h3>
          <pre className="box">{String(bug.markdown ?? JSON.stringify(bug, null, 2))}</pre>
          <button onClick={() => navigator.clipboard?.writeText(String(bug.markdown ?? ''))}>Copy markdown</button>
        </>
      )}
    </Card>
  );
}

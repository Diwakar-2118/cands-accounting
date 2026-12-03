import { FormEvent, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { qs } from '../api';
import { Card, ErrorBox, Status, useApi } from '../components';
import { humanize } from '../format';
import { ExceptionRow, moduleLabel } from '../types';

type Stage = { stage: string; status: string; exceptionCount: number; evidence: { category: string; collection: string; document: unknown }[]; notes: string[] };
type Lifecycle = { transactionRef: string; executionId: string | null; statusClass: string | null; stages: Stage[]; exceptions: ExceptionRow[]; endToEndComplete: boolean };

export default function LifecyclePage() {
  const [params, setParams] = useSearchParams();
  const ref = params.get('ref') ?? '';
  const [input, setInput] = useState(ref);
  const [open, setOpen] = useState<string | null>(null);
  const { data, error } = useApi<Lifecycle>(
    ref ? `/api/transactions/${encodeURIComponent(ref)}/lifecycle${qs({ executionId: params.get('executionId') })}` : null,
    [ref],
  );
  const submit = (e: FormEvent) => {
    e.preventDefault();
    const next = new URLSearchParams(params);
    next.set('ref', input.trim());
    setParams(next);
  };
  return (
    <>
      <div className="topbar"><h1>Transaction lifecycle</h1></div>
      <Card title="Find a transaction">
        <form className="filters" onSubmit={submit}>
          <label>Transaction reference<input value={input} onChange={(e) => setInput(e.target.value)} required /></label>
          <button className="primary" type="submit">Trace</button>
        </form>
      </Card>
      <ErrorBox error={error} />
      {data && (
        <>
          <Card title={data.transactionRef} sub={`status class: ${data.statusClass ?? '—'} · execution ${data.executionId ?? '—'}`}
            actions={<Status value={data.endToEndComplete ? 'PASS' : 'INCOMPLETE'} />}>
            <div className="stages">
              {data.stages.map((s) => {
                const tone = s.status === 'PASS' ? 'good' : s.status === 'FAIL' || s.status === 'MISSING' ? 'bad' : 'warn';
                return (
                  <button key={s.stage} className={`stage ${tone}`} style={{ textAlign: 'left' }} onClick={() => setOpen(open === s.stage ? null : s.stage)}>
                    <div style={{ fontWeight: 600 }}>{humanize(s.stage)}</div>
                    <Status value={s.status} />
                    <div className="muted" style={{ fontSize: 12 }}>{s.evidence.length} record(s) · {s.exceptionCount} exception(s)</div>
                  </button>
                );
              })}
            </div>
          </Card>
          {open && (() => {
            const s = data.stages.find((x) => x.stage === open)!;
            return (
              <Card title={`${humanize(s.stage)} – evidence`}>
                {s.notes.map((n) => <p key={n} className="muted">{n}</p>)}
                <pre className="box">{JSON.stringify(s.evidence, null, 2)}</pre>
              </Card>
            );
          })()}
          <Card title="Exceptions for this transaction">
            <table>
              <thead><tr><th>Severity</th><th>Module</th><th>Rule</th><th>Expected</th><th>Actual</th><th>Reason</th></tr></thead>
              <tbody>
                {data.exceptions.map((e) => (
                  <tr key={e.id}>
                    <td><Status value={e.severity} /></td><td>{moduleLabel(e.module)}</td><td className="mono">{e.ruleId}</td>
                    <td>{e.expectedValue}</td><td>{e.actualValue}</td><td>{e.failureReason}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </>
      )}
    </>
  );
}

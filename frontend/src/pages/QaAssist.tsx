import { FormEvent, useState } from 'react';
import { send } from '../api';
import { canRun, useMe } from '../App';
import { Card, ErrorBox, Status, useApi } from '../components';
import { humanize } from '../format';
import { MODULES } from '../types';

type Scenario = { id: string; ruleId: string; type: string; given: string; expectedResult: string };
type ScenarioResult = { baselineScenarios: Scenario[]; ai?: { generatedBy: string; ok: boolean; scenarios?: unknown[]; error?: string; model?: string } };
type Finding = { type: string; area: string; finding: string; suggestion: string };

export default function QaAssist() {
  const me = useMe();
  const status = useApi<{ ai: string; model: string; note: string }>('/api/qa-assist/status');
  const edge = useApi<{ executionId: string; findings: Finding[] }>('/api/qa-assist/edge-cases');
  const [requirement, setRequirement] = useState('');
  const [module, setModule] = useState('');
  const [result, setResult] = useState<ScenarioResult | null>(null);
  const [err, setErr] = useState<string | null>(null);

  const generate = (e: FormEvent) => {
    e.preventDefault();
    setErr(null);
    send<ScenarioResult>('POST', '/api/qa-assist/scenarios', { requirement, module: module || null }).then(setResult).catch((x) => setErr(x.message));
  };

  return (
    <>
      <div className="topbar"><h1>QA Assist</h1><span className="ai-tag">AI is advisory only</span></div>
      <div className="banner">
        {status.data?.note} AI status: <b>{status.data?.ai}</b>. Deterministic validation results are never changed by AI.
      </div>
      <ErrorBox error={status.error || edge.error || err} />
      <Card title="Requirement → test scenarios" sub="baseline scenarios come from the rule catalogue; AI suggestions are labelled">
        {canRun(me) ? (
          <form onSubmit={generate}>
            <div className="filters">
              <label>Module
                <select value={module} onChange={(e) => setModule(e.target.value)}>
                  <option value="">All</option>{MODULES.map((m) => <option key={m.key} value={m.key}>{m.label}</option>)}
                </select>
              </label>
            </div>
            <textarea style={{ width: '100%', minHeight: 90 }} value={requirement} onChange={(e) => setRequirement(e.target.value)}
              placeholder="Paste a requirement, e.g. 'Every processed incoming scheme file must have a completed journal voucher'" />
            <button className="primary" type="submit" style={{ marginTop: 8 }}>Generate scenarios</button>
          </form>
        ) : <p className="muted">Generating scenarios needs the QA analyst role.</p>}
        {result && (
          <>
            <h3 style={{ fontSize: 14 }}>Baseline scenarios ({result.baselineScenarios.length})</h3>
            <div className="table-scroll" style={{ maxHeight: 420 }}>
              <table>
                <thead><tr><th>ID</th><th>Rule</th><th>Type</th><th>Given</th><th>Expected result</th></tr></thead>
                <tbody>{result.baselineScenarios.map((s) => (
                  <tr key={s.id}><td className="mono">{s.id}</td><td className="mono">{s.ruleId}</td><td>{s.type}</td><td>{s.given}</td><td>{s.expectedResult}</td></tr>
                ))}</tbody>
              </table>
            </div>
            {result.ai && (
              <>
                <h3 style={{ fontSize: 14 }}>AI suggestions <span className="ai-tag">{result.ai.generatedBy}</span></h3>
                {result.ai.ok ? <pre className="box">{JSON.stringify(result.ai.scenarios, null, 2)}</pre>
                  : <p className="muted">Not available: {result.ai.error}</p>}
              </>
            )}
          </>
        )}
      </Card>
      <Card title="Missing edge cases" sub={`latest execution ${edge.data?.executionId ?? '—'}`}>
        <table>
          <thead><tr><th>Type</th><th>Area</th><th>Finding</th><th>Suggestion</th></tr></thead>
          <tbody>{edge.data?.findings.map((f, i) => (
            <tr key={i}><td><Status value={f.type === 'DEPENDENCY' ? 'MISSING' : 'MEDIUM'} /> {humanize(f.type)}</td><td>{f.area}</td><td>{f.finding}</td><td className="muted">{f.suggestion}</td></tr>
          ))}</tbody>
        </table>
      </Card>
    </>
  );
}

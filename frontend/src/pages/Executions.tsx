import { Link } from 'react-router-dom';
import { Card, ErrorBox, Status, useApi } from '../components';
import { fmtDateTime, groupDigits } from '../format';
import { ExecutionSummary } from '../types';

export default function Executions() {
  const { data, error } = useApi<ExecutionSummary[]>('/api/executions?limit=100');
  return (
    <>
      <div className="topbar"><h1>Execution history</h1></div>
      <ErrorBox error={error} />
      <Card title="Executions" sub="manual, scheduled and API-triggered runs">
        <div className="table-scroll">
          <table>
            <thead>
              <tr><th>Execution</th><th>Business date</th><th>Status</th><th>Trigger</th><th>Started</th><th>Ended</th>
                <th className="num">Fetched</th><th className="num">Processed</th><th className="num">Skipped</th><th className="num">Failed</th><th>Completeness</th></tr>
            </thead>
            <tbody>
              {data?.map((e) => (
                <tr key={e.id}>
                  <td className="mono"><Link to={`/exceptions?executionId=${e.id}`}>{e.id}</Link></td>
                  <td>{e.businessDate}</td>
                  <td><Status value={e.status} /></td>
                  <td>{e.trigger} · {e.triggeredBy}</td>
                  <td>{fmtDateTime(e.startedAt)}</td>
                  <td>{fmtDateTime(e.endedAt)}</td>
                  <td className="num">{groupDigits(e.totalFetched)}</td>
                  <td className="num">{groupDigits(e.totalProcessed)}</td>
                  <td className="num">{groupDigits(e.totalSkipped)}</td>
                  <td className="num">{groupDigits(e.totalFailed)}</td>
                  <td><Status value={e.completenessHolds ? 'PASS' : 'FAIL'} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>
    </>
  );
}

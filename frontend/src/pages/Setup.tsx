import { useState } from 'react';
import { get, send } from '../api';
import { isAdmin, useMe } from '../App';
import { Card, ErrorBox, Status, useApi } from '../components';
import { groupDigits } from '../format';
import { Dependency } from '../types';

type Discovery = {
  collections: { name: string; estimatedCount: number; sampled: number; fields: { path: string; types: Record<string, number>; presence: number }[]; indexes: unknown[] }[];
  mappingCheck: { category: string; collection: string; collectionExists: boolean; mappedPathsNotSeenInSample: string[]; hasBusinessDateIndex: boolean }[];
};

export default function Setup() {
  const me = useMe();
  const deps = useApi<Dependency[]>('/api/dependencies');
  const cfg = useApi<{ config: Record<string, unknown>; loadError?: string }>('/api/config');
  const specs = useApi<{ rules: unknown[]; files: string[]; directory: string; issues: string[] }>('/api/specs');
  const [disc, setDisc] = useState<Discovery | null>(null);
  const [err, setErr] = useState<string | null>(null);

  return (
    <>
      <div className="topbar"><h1>Configuration &amp; dependencies</h1></div>
      <ErrorBox error={deps.error || cfg.error || err} />
      <Card title="Dependency register" sub="what is still needed before a module can be complete">
        <table>
          <thead><tr><th>ID</th><th>Dependency</th><th>Blocks</th><th>State</th><th>Detail</th></tr></thead>
          <tbody>
            {deps.data?.map((d) => (
              <tr key={d.id}><td className="mono">{d.id}</td><td>{d.name}</td><td>{d.blocks}</td><td><Status value={d.state} /></td><td className="muted">{d.detail}</td></tr>
            ))}
          </tbody>
        </table>
      </Card>
      <Card title="Scheme specifications" sub={specs.data?.directory || 'no specification directory configured'}>
        <p>{specs.data?.rules.length ?? 0} rule(s) loaded from {specs.data?.files.length ?? 0} file(s). Mastercard / Visa field rules are never invented:
          without the approved specification the scheme spec module reports INCOMPLETE.</p>
        {specs.data?.issues.map((i) => <p key={i} className="error">{i}</p>)}
      </Card>
      {isAdmin(me) && (
        <Card title="Schema discovery" sub="samples the source collections (read-only)"
          actions={<span style={{ display: 'flex', gap: 8 }}>
            <button onClick={() => send('POST', '/api/config/reload', {}).then(() => cfg.reload()).catch((e) => setErr(e.message))}>Reload configuration</button>
            <button className="primary" onClick={() => get<Discovery>('/api/discovery').then(setDisc).catch((e) => setErr(e.message))}>Run discovery</button>
          </span>}>
          {disc && (
            <>
              <table>
                <thead><tr><th>Category</th><th>Collection</th><th>Exists</th><th>Business-date index</th><th>Mapped paths not seen in sample</th></tr></thead>
                <tbody>
                  {disc.mappingCheck.map((m) => (
                    <tr key={m.category}><td>{m.category}</td><td className="mono">{m.collection}</td>
                      <td><Status value={m.collectionExists ? 'PASS' : 'FAIL'} /></td>
                      <td><Status value={m.hasBusinessDateIndex ? 'PASS' : 'MEDIUM'} /></td>
                      <td className="mono">{m.mappedPathsNotSeenInSample.join(', ')}</td></tr>
                  ))}
                </tbody>
              </table>
              <h3 style={{ fontSize: 14 }}>Collections</h3>
              <table>
                <thead><tr><th>Collection</th><th className="num">Estimated documents</th><th className="num">Sampled</th><th className="num">Fields</th></tr></thead>
                <tbody>{disc.collections.map((c) => (
                  <tr key={c.name}><td className="mono">{c.name}</td><td className="num">{groupDigits(c.estimatedCount)}</td><td className="num">{c.sampled}</td><td className="num">{c.fields.length}</td></tr>
                ))}</tbody>
              </table>
            </>
          )}
        </Card>
      )}
      <Card title="Active configuration" sub={cfg.data?.loadError ? `load error: ${cfg.data.loadError}` : undefined}>
        <pre className="box">{JSON.stringify(cfg.data?.config ?? {}, null, 2)}</pre>
      </Card>
    </>
  );
}

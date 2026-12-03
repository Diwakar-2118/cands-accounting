import { Fragment, useEffect, useState } from 'react';
import { get, send } from '../api';
import { isAdmin, useMe } from '../App';
import { Card, ErrorBox, Status, useApi } from '../components';
import { fmtDateTime, groupDigits } from '../format';
import { Dependency } from '../types';

type SourceStatus = { configured: boolean; reachable: boolean; database?: string; redactedUri?: string; latencyMs?: number; problem?: string };
type SourceView = {
  origin?: string | null;
  note?: string | null;
  uri?: string | null;
  database?: string | null;
  username?: string | null;
  authSource?: string | null;
  passwordSet: boolean;
  secretKeyConfigured: boolean;
  status: SourceStatus;
};
type Probe = {
  ok: boolean;
  problem?: string;
  latencyMs?: number;
  collectionCount?: number;
  collections?: string[];
  roles?: string[];
  readOnlyUser?: boolean;
  warnings?: string[];
  applied?: boolean;
};
type CategorySummary = { category: string; collection: string | null; configured: boolean; fields: number; unmappedFields: number };
type Summary = { label?: string; businessTimezone?: string; categories: CategorySummary[]; ttCodeRules: number; schemeGroupsConfigured: boolean };
type MappingView = {
  yaml: string | null;
  origin?: string | null;
  loadError?: string | null;
  loadedAt?: string;
  editable: boolean;
  summary?: Summary | null;
  versions: { version: number; savedBy: string; savedAt: string; comment?: string }[];
};
type Validation = { valid: boolean; error?: string; summary?: Summary; version?: number };
type Discovery = {
  collections: { name: string; estimatedCount: number; sampled: number; fields: { path: string; types: Record<string, number>; presence: number }[] }[];
  mappingCheck: { category: string; collection: string; collectionExists: boolean; mappedPathsNotSeenInSample: string[]; hasBusinessDateIndex: boolean }[];
};

/** One page for everything the platform needs to run on real data: source connection, mapping, discovery, dependencies. */
export default function Configuration() {
  const me = useMe();
  const admin = isAdmin(me);
  return (
    <>
      <div className="topbar">
        <h1>Configuration</h1>
        <span className="muted">All times are shown in Indian Standard Time (IST)</span>
      </div>
      {admin ? <SourceSection /> : <SourceStatusOnly />}
      {admin && <MappingSection />}
      {admin && <DiscoverySection />}
      <DependencySection />
    </>
  );
}

// ---------------------------------------------------------------------------------------------- source

function SourceStatusOnly() {
  const { data, error } = useApi<SourceStatus>('/api/source/status');
  return (
    <Card title="1. C&S source database (read-only)" actions={<Status value={data?.reachable ? 'SATISFIED' : 'MISSING'} />}>
      <ErrorBox error={error} />
      <p>Database <b>{data?.database ?? '—'}</b> · {data?.reachable ? `reachable (${data.latencyMs} ms)` : data?.problem ?? 'not configured'}</p>
      <p className="muted">Only an administrator can change the connection.</p>
    </Card>
  );
}

function SourceSection() {
  const { data, error, reload } = useApi<SourceView>('/api/configuration/source');
  const [form, setForm] = useState({ uri: '', database: '', username: '', password: '', authSource: 'admin' });
  const [probe, setProbe] = useState<Probe | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);

  useEffect(() => {
    if (data) {
      setForm((f) => ({ ...f, database: data.database ?? '', username: data.username ?? '', authSource: data.authSource ?? 'admin' }));
    }
  }, [data]);

  const set = (k: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) => setForm({ ...form, [k]: e.target.value });
  const run = async (kind: 'test' | 'apply') => {
    setBusy(kind);
    setErr(null);
    try {
      const r = kind === 'test'
        ? await send<Probe>('POST', '/api/configuration/source/test', form)
        : await send<Probe>('PUT', '/api/configuration/source', form);
      setProbe(r);
      if (kind === 'apply' && r.applied) {
        setForm((f) => ({ ...f, password: '', uri: '' }));
        reload();
      }
    } catch (e) {
      setErr((e as Error).message);
    } finally {
      setBusy(null);
    }
  };

  const st = data?.status;
  return (
    <Card
      title="1. C&S source database (read-only)"
      sub={data?.origin ? `set from ${data.origin}` : 'not connected'}
      actions={<Status value={st?.reachable ? 'SATISFIED' : 'MISSING'} />}
    >
      <ErrorBox error={error || err} />
      <p style={{ marginTop: 0 }}>
        {st?.reachable
          ? <>Connected to <b>{st.database}</b> ({st.latencyMs} ms) · <span className="mono">{data?.uri}</span></>
          : <>Not connected – {st?.problem ?? 'enter the connection below'}</>}
      </p>
      {data?.note && <div className="banner">{data.note}</div>}
      <div className="form-grid">
        <label>Connection string<input value={form.uri} onChange={set('uri')} placeholder={data?.uri ? `${data.uri} (leave empty to keep)` : 'mongodb+srv://host/…'} autoComplete="off" /></label>
        <label>Database<input value={form.database} onChange={set('database')} placeholder="C&S database name" /></label>
        <label>Username<input value={form.username} onChange={set('username')} placeholder="read-only user" autoComplete="off" /></label>
        <label>Password<input type="password" value={form.password} onChange={set('password')} placeholder={data?.passwordSet ? '•••••• (leave empty to keep)' : ''} autoComplete="new-password" /></label>
        <label>Auth database<input value={form.authSource} onChange={set('authSource')} /></label>
      </div>
      <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap', margin: '10px 0' }}>
        <button onClick={() => run('test')} disabled={!!busy}>{busy === 'test' ? 'Testing…' : 'Test connection'}</button>
        <button className="primary" onClick={() => run('apply')} disabled={!!busy}>{busy === 'apply' ? 'Applying…' : 'Save & connect'}</button>
        <span className="muted" style={{ fontSize: 12 }}>
          The platform only reads this database. Use a user with the <b>read</b> role only.
          {data && !data.secretKeyConfigured && ' Passwords are not saved to disk unless PLATFORM_SECRET_KEY is set.'}
        </span>
      </div>
      {probe && (
        <div className={`probe ${probe.ok ? 'ok' : 'bad'}`}>
          {probe.ok ? (
            <>
              <b>{probe.applied ? '✓ Connected and saved' : '✓ Connection works'}</b> · {probe.latencyMs} ms · {groupDigits(probe.collectionCount ?? 0)} collections
              {probe.roles && probe.roles.length > 0 && <> · roles: <span className="mono">{probe.roles.join(', ')}</span></>}
              {probe.readOnlyUser && <span className="badge good" style={{ marginLeft: 8 }}>✓ read-only user</span>}
            </>
          ) : (
            <b>✕ {probe.problem}</b>
          )}
          {probe.warnings?.map((w) => <div key={w} className="txt-bad" style={{ marginTop: 4 }}>⚠ {w}</div>)}
          {probe.collections && probe.collections.length > 0 && (
            <div className="chips">{probe.collections.map((c) => <span key={c} className="chip mono">{c}</span>)}</div>
          )}
        </div>
      )}
    </Card>
  );
}

// ---------------------------------------------------------------------------------------------- mapping

function MappingSection() {
  const { data, error, reload } = useApi<MappingView>('/api/configuration/mapping');
  const [yaml, setYaml] = useState('');
  const [comment, setComment] = useState('');
  const [result, setResult] = useState<Validation | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [dirty, setDirty] = useState(false);

  useEffect(() => {
    if (data && !dirty) setYaml(data.yaml ?? '');
  }, [data, dirty]);

  const act = async (kind: 'validate' | 'save') => {
    setErr(null);
    try {
      const r = kind === 'validate'
        ? await send<Validation>('POST', '/api/configuration/mapping/validate', { yaml })
        : await send<Validation>('PUT', '/api/configuration/mapping', { yaml, comment });
      setResult(r);
      if (kind === 'save' && r.valid) {
        setDirty(false);
        setComment('');
        reload();
      }
    } catch (e) {
      setErr((e as Error).message);
    }
  };
  const loadTemplate = async () => {
    try {
      setYaml(await get<string>('/api/configuration/mapping/template'));
      setDirty(true);
      setResult(null);
    } catch (e) {
      setErr((e as Error).message);
    }
  };

  const summary = result?.summary ?? data?.summary;
  return (
    <Card
      title="2. Data mapping"
      sub={data?.origin ? `active: ${data.origin}` : 'no mapping yet – every module reports NOT CONFIGURED'}
      actions={data?.loadedAt ? <span className="muted" style={{ fontSize: 12 }}>loaded {fmtDateTime(data.loadedAt)}</span> : undefined}
    >
      <ErrorBox error={error || err} />
      <p className="muted" style={{ marginTop: 0 }}>
        Collections, fields, statuses, schemes, processors and TT codes of your C&amp;S database. Nothing is assumed:
        anything left as <span className="mono">&lt;TBD&gt;</span> stays unmapped and its module reports NOT CONFIGURED.
        Start from the template, fill it using <b>Run discovery</b> below, validate, then save.
      </p>
      {!data?.editable && data && <div className="banner">The mapping comes from PLATFORM_CONFIG_FILE and is read-only here.</div>}
      <textarea
        className="yaml"
        spellCheck={false}
        value={yaml}
        readOnly={!data?.editable}
        onChange={(e) => { setYaml(e.target.value); setDirty(true); setResult(null); }}
        placeholder="Load the template to start"
      />
      {data?.editable && (
        <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap', margin: '10px 0' }}>
          <button onClick={loadTemplate}>Load template</button>
          <button onClick={() => act('validate')} disabled={!yaml.trim()}>Validate</button>
          <input value={comment} onChange={(e) => setComment(e.target.value)} placeholder="What changed (optional)" style={{ flex: '1 1 220px' }} />
          <button className="primary" onClick={() => act('save')} disabled={!yaml.trim()}>Save as new version</button>
          {dirty && <span className="muted" style={{ fontSize: 12 }}>unsaved changes</span>}
        </div>
      )}
      {result && (
        <div className={`probe ${result.valid ? 'ok' : 'bad'}`}>
          {result.valid ? <b>✓ Valid{result.version ? ` – saved as version ${result.version} and applied` : ''}</b> : <b>✕ {result.error}</b>}
        </div>
      )}
      {summary && (
        <div className="table-scroll" style={{ marginTop: 10 }}>
          <table>
            <thead>
              <tr><th>Category</th><th>Collection</th><th>Status</th><th className="num">Fields</th><th className="num">Still &lt;TBD&gt;</th></tr>
            </thead>
            <tbody>
              {summary.categories.map((c) => (
                <tr key={c.category}>
                  <td>{c.category}</td>
                  <td className="mono">{c.collection ?? '—'}</td>
                  <td><Status value={c.configured ? 'SATISFIED' : 'MISSING'} /></td>
                  <td className="num">{c.fields}</td>
                  <td className={`num${c.unmappedFields ? ' txt-bad' : ''}`}>{c.unmappedFields}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <p className="muted" style={{ fontSize: 12 }}>
            Business time zone: <b>{summary.businessTimezone}</b> · TT code rules: <b>{summary.ttCodeRules}</b> · scheme groups:{' '}
            <b>{summary.schemeGroupsConfigured ? 'configured' : 'not configured'}</b>
          </p>
        </div>
      )}
      {data && data.versions.length > 0 && (
        <details style={{ marginTop: 8 }}>
          <summary>Version history ({data.versions.length})</summary>
          <table>
            <tbody>
              {data.versions.map((v) => (
                <tr key={v.version}><td>v{v.version}</td><td>{fmtDateTime(v.savedAt)}</td><td>{v.savedBy}</td><td className="muted">{v.comment}</td></tr>
              ))}
            </tbody>
          </table>
        </details>
      )}
    </Card>
  );
}

// ---------------------------------------------------------------------------------------------- discovery

function DiscoverySection() {
  const [disc, setDisc] = useState<Discovery | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [open, setOpen] = useState<string | null>(null);
  const run = () => {
    setBusy(true);
    setErr(null);
    get<Discovery>('/api/discovery').then(setDisc).catch((e) => setErr(e.message)).finally(() => setBusy(false));
  };
  return (
    <Card title="3. Schema discovery" sub="samples the source collections (read-only) to fill the mapping"
          actions={<button className="primary" onClick={run} disabled={busy}>{busy ? 'Running…' : 'Run discovery'}</button>}>
      <ErrorBox error={err} />
      {!disc && <p className="muted">Connect the source database first, then run discovery to see every collection and its fields.</p>}
      {disc && (
        <>
          {disc.mappingCheck.length > 0 && (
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
          )}
          <h3 style={{ fontSize: 14 }}>Collections – click one to see its fields</h3>
          <table>
            <thead><tr><th>Collection</th><th className="num">Estimated documents</th><th className="num">Sampled</th><th className="num">Fields</th></tr></thead>
            <tbody>
              {disc.collections.map((c) => (
                <Fragment key={c.name}>
                  <tr className="clickable" onClick={() => setOpen(open === c.name ? null : c.name)}>
                    <td className="mono">{open === c.name ? '▾' : '▸'} {c.name}</td>
                    <td className="num">{groupDigits(c.estimatedCount)}</td><td className="num">{c.sampled}</td><td className="num">{c.fields.length}</td>
                  </tr>
                  {open === c.name && (
                    <tr>
                      <td colSpan={4}>
                        <table>
                          <thead><tr><th>Field path</th><th>Types seen</th><th className="num">Present in</th></tr></thead>
                          <tbody>
                            {c.fields.map((f) => (
                              <tr key={f.path}><td className="mono">{f.path}</td>
                                <td className="mono">{Object.entries(f.types).map(([t, n]) => `${t} (${n})`).join(', ')}</td>
                                <td className="num">{f.presence}</td></tr>
                            ))}
                          </tbody>
                        </table>
                      </td>
                    </tr>
                  )}
                </Fragment>
              ))}
            </tbody>
          </table>
        </>
      )}
    </Card>
  );
}

// ---------------------------------------------------------------------------------------------- dependencies

function DependencySection() {
  const deps = useApi<Dependency[]>('/api/dependencies');
  const specs = useApi<{ rules: unknown[]; files: string[]; directory: string; issues: string[] }>('/api/specs');
  return (
    <Card title="4. Dependencies" sub="what is still needed before a module can be complete">
      <ErrorBox error={deps.error} />
      <table>
        <thead><tr><th>ID</th><th>Dependency</th><th>Blocks</th><th>State</th><th>Detail</th></tr></thead>
        <tbody>
          {deps.data?.map((d) => (
            <tr key={d.id}><td className="mono">{d.id}</td><td>{d.name}</td><td>{d.blocks}</td><td><Status value={d.state} /></td><td className="muted">{d.detail}</td></tr>
          ))}
        </tbody>
      </table>
      <p className="muted" style={{ fontSize: 12 }}>
        Scheme specifications: {specs.data?.rules.length ?? 0} rule(s) from {specs.data?.files.length ?? 0} file(s)
        {specs.data?.directory && specs.data.directory !== 'null' ? ` in ${specs.data.directory}` : ''}. Mastercard / Visa field rules are never invented.
      </p>
    </Card>
  );
}

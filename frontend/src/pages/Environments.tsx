import { useEffect, useState } from 'react';
import { get, send } from '../api';
import { useEnv } from '../App';
import { Card, ErrorBox, Status } from '../components';
import { fmtDateTime, groupDigits } from '../format';

type UrlEntry = { label: string; url: string };
type SchemeGroup = { group: string; values: string };
type EnvDetail = {
  code: string;
  name: string;
  uri?: string | null;
  uriSet: boolean;
  database?: string | null;
  username?: string | null;
  passwordSet: boolean;
  authSource?: string | null;
  caFile?: string | null;
  clientCertificateKeyFile?: string | null;
  urls: UrlEntry[];
  liveSync: boolean;
  liveSyncMinutes: number;
  active: boolean;
  updatedBy?: string;
  updatedAt?: string;
  secretKeyConfigured: boolean;
  apiUamUrl?: string | null;
  apiCandsUrl?: string | null;
  apiAcqUrl?: string | null;
  apiSwitchUrl?: string | null;
  apiUsername?: string | null;
  apiPasswordSet: boolean;
  schemeGroups: SchemeGroup[];
};
type Probe = {
  ok: boolean;
  problem?: string;
  latencyMs?: number;
  database?: string;
  collectionCount?: number;
  collections?: string[];
  roles?: string[];
  readOnlyUser?: boolean;
  warnings?: string[];
};

const EMPTY_FORM = {
  name: '', uri: '', database: '', username: '', password: '', authSource: '',
  caFile: '', clientCertificateKeyFile: '', liveSync: false, liveSyncMinutes: 15, urls: [] as UrlEntry[],
  apiUamUrl: '', apiCandsUrl: '', apiAcqUrl: '', apiSwitchUrl: '', apiUsername: '', apiPassword: '', schemeGroups: [] as SchemeGroup[],
};

/** Configuration page: one card per environment (QA, UAT, …) – source DB, TLS files, application URLs, live sync. */
export default function EnvironmentsSection() {
  const env = useEnv();
  const codes = env.list?.environments.map((e) => e.code) ?? [];
  const [selected, setSelected] = useState<string | null>(null);
  const [adding, setAdding] = useState('');
  const current = selected ?? env.list?.active ?? codes[0] ?? null;

  const create = async () => {
    const code = adding.trim().toUpperCase();
    if (!code) return;
    await send('PUT', `/api/configuration/environments/${code}`, { name: code });
    setAdding('');
    env.reload();
    setSelected(code);
  };

  return (
    <Card title="1. Environments" sub="each environment has its own read-only source database, application URLs and live sync">
      <div className="env-tabs" role="tablist">
        {env.list?.environments.map((e) => (
          <button key={e.code} role="tab" aria-selected={e.code === current} className={e.code === current ? 'on' : ''} onClick={() => setSelected(e.code)}>
            <span className={`dot ${e.sourceConfigured ? 'set' : ''}`} />
            {e.name}
            {e.active && <span className="badge good" style={{ marginLeft: 6 }}>active</span>}
          </button>
        ))}
        <span className="env-add">
          <input value={adding} onChange={(e) => setAdding(e.target.value)} placeholder="New code, e.g. QA" maxLength={20} />
          <button onClick={create} disabled={!adding.trim()}>+ Add</button>
        </span>
      </div>
      {codes.length === 0 && <p className="muted">No environment yet. Add <b>QA</b> and <b>UAT</b> above, then enter each one's connection.</p>}
      {current && codes.includes(current) && <EnvironmentForm key={current} code={current} />}
    </Card>
  );
}

function EnvironmentForm({ code }: { code: string }) {
  const env = useEnv();
  const [data, setData] = useState<EnvDetail | null>(null);
  const [form, setForm] = useState(EMPTY_FORM);
  const [probe, setProbe] = useState<Probe | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const [editing, setEditing] = useState(false);

  const load = () =>
    get<EnvDetail>(`/api/configuration/environments/${code}`)
      .then((d) => {
        setData(d);
        setForm({
          ...EMPTY_FORM,
          name: d.name ?? code,
          database: d.database ?? '',
          username: d.username ?? '',
          authSource: d.authSource ?? '',
          caFile: d.caFile ?? '',
          clientCertificateKeyFile: d.clientCertificateKeyFile ?? '',
          liveSync: d.liveSync,
          liveSyncMinutes: d.liveSyncMinutes,
          urls: d.urls ?? [],
          apiUamUrl: d.apiUamUrl ?? '',
          apiCandsUrl: d.apiCandsUrl ?? '',
          apiAcqUrl: d.apiAcqUrl ?? '',
          apiSwitchUrl: d.apiSwitchUrl ?? '',
          apiUsername: d.apiUsername ?? '',
          schemeGroups: d.schemeGroups ?? [],
        });
      })
      .catch((e) => setErr((e as Error).message));
  useEffect(() => {
    load();
  }, [code]);

  const set = (k: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) => setForm({ ...form, [k]: e.target.value });
  const act = async (kind: 'test' | 'save' | 'activate') => {
    setBusy(kind);
    setErr(null);
    setSaved(false);
    try {
      if (kind === 'test') setProbe(await send<Probe>('POST', `/api/configuration/environments/${code}/test`, form));
      if (kind === 'save') {
        await send('PUT', `/api/configuration/environments/${code}`, form);
        setSaved(true);
        setEditing(false);
        await load();
      }
      if (kind === 'activate') await send('POST', `/api/environments/${code}/activate`, {});
      env.reload();
    } catch (e) {
      setErr((e as Error).message);
    } finally {
      setBusy(null);
    }
  };
  const setGroup = (i: number, k: keyof SchemeGroup, v: string) =>
    setForm({ ...form, schemeGroups: form.schemeGroups.map((g, j) => (j === i ? { ...g, [k]: v } : g)) });
  const setUrl = (i: number, k: keyof UrlEntry, v: string) =>
    setForm({ ...form, urls: form.urls.map((u, j) => (j === i ? { ...u, [k]: v } : u)) });

  const startEdit = () => { setSaved(false); setEditing(true); };
  const cancelEdit = () => { setEditing(false); setErr(null); load(); };

  if (!data) return <ErrorBox error={err} />;
  return (
    <div className="env-form">
      <ErrorBox error={err} />
      <div className="env-head">
        <div>
          <b style={{ fontSize: 16 }}>{data.name}</b> <span className="mono muted">{data.code}</span>
          <div className="muted" style={{ fontSize: 12 }}>
            {data.updatedAt ? `last changed ${fmtDateTime(data.updatedAt)} by ${data.updatedBy}` : 'not saved yet'}
          </div>
        </div>
        <div className="env-head-actions">
          {data.active ? <Status value="ACTIVE" /> : (
            <button onClick={() => act('activate')} disabled={!!busy || editing}>{busy === 'activate' ? 'Switching…' : `Switch platform to ${data.code}`}</button>
          )}
          {!editing && <button className="primary" onClick={startEdit}>✎ Edit</button>}
        </div>
      </div>
      {editing
        ? <div className="edit-note">Editing {data.code} – click <b>Save environment</b> to apply or <b>Cancel</b> to discard.</div>
        : <div className="muted" style={{ fontSize: 12, marginTop: 6 }}>Read-only view – click <b>Edit</b> to change this environment.</div>}

      <fieldset className="plain-fieldset" disabled={!editing}>

      <h3 className="sub-h">Source database <span className="muted">(read-only user)</span></h3>
      <div className="form-grid">
        <label>Display name<input value={form.name} onChange={set('name')} /></label>
        <label className="wide">
          Connection string
          <input value={form.uri} onChange={set('uri')} autoComplete="off"
            placeholder={data.uriSet ? `${data.uri}  (saved – leave empty to keep)` : 'mongodb://user:password@host1:27717,host2:27717/db?replicaSet=…&tls=true'} />
        </label>
        <label>Database<input value={form.database} onChange={set('database')} placeholder="taken from the connection string" /></label>
        <label>Username<input value={form.username} onChange={set('username')} placeholder="if not in the connection string" autoComplete="off" /></label>
        <label>Password<input type="password" value={form.password} onChange={set('password')} placeholder={data.passwordSet ? '•••••• (saved)' : ''} autoComplete="new-password" /></label>
        <label>Auth database<input value={form.authSource} onChange={set('authSource')} placeholder="admin" /></label>
        <label className="wide">CA file (.crt / .pem)<input value={form.caFile} onChange={set('caFile')} placeholder="path on the server, or tlsCAFile in the connection string" /></label>
        <label className="wide">Client certificate + key (.pem)<input value={form.clientCertificateKeyFile} onChange={set('clientCertificateKeyFile')} placeholder="path on the server, or tlsCertificateKeyFile in the connection string" /></label>
      </div>
      {!data.secretKeyConfigured && <div className="banner">PLATFORM_SECRET_KEY is not set on the server – connection strings with credentials cannot be saved.</div>}

      <h3 className="sub-h">Application URLs</h3>
      <div className="url-list">
        {form.urls.map((u, i) => (
          <div key={i} className="url-row">
            <input value={u.label} onChange={(e) => setUrl(i, 'label', e.target.value)} placeholder="Name, e.g. C&S portal" />
            <input value={u.url} onChange={(e) => setUrl(i, 'url', e.target.value)} placeholder="https://…" />
            {u.url && /^https?:\/\//i.test(u.url) && <a href={u.url} target="_blank" rel="noreferrer">open ↗</a>}
            <button className="link" onClick={() => setForm({ ...form, urls: form.urls.filter((_, j) => j !== i) })} aria-label="Remove URL">✕</button>
          </div>
        ))}
        <button onClick={() => setForm({ ...form, urls: [...form.urls, { label: '', url: '' }] })}>+ Add URL</button>
      </div>

      <h3 className="sub-h">C&amp;S application API <span className="muted">(dashboard platform &amp; scheme counts)</span></h3>
      <div className="form-grid">
        <label>UAM URL<input value={form.apiUamUrl} onChange={set('apiUamUrl')} placeholder="https://ops-uam.…" /></label>
        <label>C&amp;S URL<input value={form.apiCandsUrl} onChange={set('apiCandsUrl')} placeholder="https://ops-cands.…" /></label>
        <label>Acquiring (Ops) URL<input value={form.apiAcqUrl} onChange={set('apiAcqUrl')} placeholder="https://ops.…" /></label>
        <label>Switch URL<input value={form.apiSwitchUrl} onChange={set('apiSwitchUrl')} placeholder="https://admin-swt.…" /></label>
        <label>UAM user<input value={form.apiUsername} onChange={set('apiUsername')} autoComplete="off" /></label>
        <label>UAM password<input type="password" value={form.apiPassword} onChange={set('apiPassword')} placeholder={data.apiPasswordSet ? '•••••• (saved)' : ''} autoComplete="new-password" /></label>
      </div>
      <div className="muted" style={{ fontSize: 12, margin: '10px 0 6px' }}>
        Scheme groups on the dashboard – exact <span className="mono">schemeCode</span> values from the C&amp;S API, comma separated. Codes in no group are shown as “Not grouped”.
      </div>
      <div className="url-list">
        {form.schemeGroups.map((g, i) => (
          <div key={i} className="url-row">
            <input value={g.group} onChange={(e) => setGroup(i, 'group', e.target.value)} placeholder="Group, e.g. BNPL" />
            <input value={g.values} onChange={(e) => setGroup(i, 'values', e.target.value)} placeholder="schemeCode values, e.g. VISA, MC" className="mono" />
            <span />
            <button className="link" onClick={() => setForm({ ...form, schemeGroups: form.schemeGroups.filter((_, j) => j !== i) })} aria-label="Remove group">✕</button>
          </div>
        ))}
        <button onClick={() => setForm({ ...form, schemeGroups: [...form.schemeGroups, { group: '', values: '' }] })}>+ Add group</button>
      </div>

      <h3 className="sub-h">Live sync</h3>
      <div className="live-row">
        <label className="switch">
          <input type="checkbox" checked={form.liveSync} onChange={(e) => setForm({ ...form, liveSync: e.target.checked })} />
          <span>Re-run today's validation from this database automatically</span>
        </label>
        <label>
          every
          <input type="number" min={1} max={1440} value={form.liveSyncMinutes}
            onChange={(e) => setForm({ ...form, liveSyncMinutes: Number(e.target.value) || 15 })} style={{ width: 70 }} />
          minutes
        </label>
      </div>

      </fieldset>

      <div className="env-actions">
        <button onClick={() => act('test')} disabled={!!busy}>{busy === 'test' ? 'Testing…' : 'Test connection'}</button>
        {editing ? (
          <>
            <button className="primary" onClick={() => act('save')} disabled={!!busy}>{busy === 'save' ? 'Saving…' : 'Save environment'}</button>
            <button onClick={cancelEdit} disabled={!!busy}>Cancel</button>
          </>
        ) : (
          <button className="primary" onClick={startEdit}>✎ Edit</button>
        )}
        {saved && <span className="txt-good">✓ Saved{data.active ? ' and reconnected' : ''}</span>}
        <span className="muted" style={{ fontSize: 12 }}>Passwords and connection strings are stored encrypted and never shown again.</span>
      </div>

      {probe && (
        <div className={`probe ${probe.ok ? 'ok' : 'bad'}`}>
          {probe.ok ? (
            <>
              <b>✓ Connection works</b> · {probe.database} · {probe.latencyMs} ms · {groupDigits(probe.collectionCount ?? 0)} collections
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
    </div>
  );
}

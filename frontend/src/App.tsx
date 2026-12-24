import { createContext, useContext, useEffect, useState } from 'react';
import { NavLink, Navigate, Route, Routes } from 'react-router-dom';
import { clearCredentials, get, hasCredentials, send } from './api';
import { fmtTime } from './format';
import { MODULES, Me } from './types';
import Login from './pages/Login';
import Dashboard from './pages/Dashboard';
import ModulePage from './pages/ModulePage';
import Exceptions from './pages/Exceptions';
import Lifecycle from './pages/Lifecycle';
import Executions from './pages/Executions';
import Setup from './pages/Setup';
import QaAssist from './pages/QaAssist';
import CandsTransactions from './pages/CandsTransactions';
import AccountingEntry from './pages/AccountingEntry';
import Payments from './pages/Payments';
import TransactionDetail from './pages/TransactionDetail';
import AccountingLedger from './pages/AccountingLedger';

const MeContext = createContext<Me | null>(null);
export const useMe = () => useContext(MeContext);
export const canRun = (me: Me | null) => !!me && me.roles.some((r) => r === 'QA_ANALYST' || r === 'ADMIN');
export const isAdmin = (me: Me | null) => !!me && me.roles.includes('ADMIN');

export type EnvList = {
  environments: { code: string; name: string; active: boolean; sourceConfigured: boolean; liveSync: boolean; liveSyncMinutes: number; urls: { label: string; url: string }[] }[];
  active: string | null;
  activeName: string | null;
  source: { configured: boolean; reachable: boolean; database?: string; problem?: string };
  liveSync: { enabled: boolean; intervalMinutes: number | null; lastRun: string | null; nextRun: string | null; waitingFor: string | null };
};
type EnvCtx = { list: EnvList | null; reload: () => void; version: number };
const EnvContext = createContext<EnvCtx>({ list: null, reload: () => {}, version: 0 });
export const useEnv = () => useContext(EnvContext);

export default function App() {
  const [me, setMe] = useState<Me | null>(null);
  const [checked, setChecked] = useState(false);

  const refresh = () => {
    if (!hasCredentials()) {
      setMe(null);
      setChecked(true);
      return;
    }
    get<Me>('/api/me')
      .then(setMe)
      .catch(() => setMe(null))
      .finally(() => setChecked(true));
  };
  useEffect(refresh, []);

  const [envs, setEnvs] = useState<EnvList | null>(null);
  const [version, setVersion] = useState(0);
  const [switching, setSwitching] = useState<string | null>(null);
  const loadEnvs = () => {
    if (hasCredentials()) get<EnvList>('/api/environments').then(setEnvs).catch(() => {});
  };
  useEffect(() => {
    if (!me) return;
    loadEnvs();
    const t = setInterval(loadEnvs, 30000);
    return () => clearInterval(t);
  }, [me]);
  const activate = async (code: string) => {
    setSwitching(code);
    try {
      await send('POST', `/api/environments/${code}/activate`, {});
      loadEnvs();
      setVersion((v) => v + 1);
    } catch (e) {
      alert((e as Error).message);
    } finally {
      setSwitching(null);
    }
  };

  if (!checked) return null;
  if (!me) return <Login onLogin={refresh} />;

  const NAV_MODULES = MODULES.filter((m) => !m.hidden);
  const groups = Array.from(new Set(NAV_MODULES.map((m) => m.group)));
  return (
    <MeContext.Provider value={me}>
     <EnvContext.Provider value={{ list: envs, reload: loadEnvs, version }}>
      <div className="shell">
        <nav className="side" aria-label="Main">
          <div className="brand">
            <Mark />
            <div>
              C&amp;S → Accounting
              <small>Validation &amp; Reconciliation</small>
            </div>
          </div>
          <NavLink to="/" end>Dashboard</NavLink>
          <NavLink to="/cands-transactions">C&amp;S Transactions</NavLink>
          <NavLink to="/payments">Payments</NavLink>
          <NavLink to="/accounting-entry">Accounting Entry</NavLink>
          <NavLink to="/accounting-ledger">Accounting Ledger</NavLink>
          <NavLink to="/exceptions">Exceptions</NavLink>
          <NavLink to="/lifecycle">Transaction Lifecycle</NavLink>
          {groups.map((g) => (
            <div key={g}>
              <div className="nav-group">{g}</div>
              {NAV_MODULES.filter((m) => m.group === g).map((m) => (
                <NavLink key={m.key} to={`/module/${m.key}`}>{m.label}</NavLink>
              ))}
            </div>
          ))}
          <div className="nav-group">Platform</div>
          <NavLink to="/executions">Execution History</NavLink>
          <NavLink to="/setup">Configuration</NavLink>
          <NavLink to="/qa-assist">Test &amp; Bug Generation</NavLink>
        </nav>
        <main className="main">
          <div className="topbar appbar">
            <div className="env-switch" role="group" aria-label="Environment">
              <span className="env-label">Environment</span>
              {envs && envs.environments.length > 0 ? (
                envs.environments.map((e) => (
                  <button
                    key={e.code}
                    className={e.active ? 'on' : ''}
                    disabled={!!switching || e.active || !canRun(me)}
                    title={canRun(me) ? `Read from ${e.name}` : 'Only QA analysts and admins can switch'}
                    onClick={() => activate(e.code)}
                  >
                    {switching === e.code ? '…' : e.code}
                  </button>
                ))
              ) : (
                <NavLink to="/setup" className="env-empty">Set up QA / UAT →</NavLink>
              )}
              {envs?.active && <LivePill env={envs} />}
            </div>
            <span className="who">
              {me.username} · {me.roles.join(', ')}
              <button
                onClick={() => {
                  clearCredentials();
                  setMe(null);
                }}
              >
                Sign out
              </button>
            </span>
          </div>
          <Routes key={version}>
            <Route path="/" element={<Dashboard />} />
            <Route path="/module/:name" element={<ModulePage />} />
            <Route path="/cands-transactions" element={<CandsTransactions />} />
            <Route path="/cands-transactions/view" element={<TransactionDetail />} />
            <Route path="/payments" element={<Payments />} />
            <Route path="/accounting-entry" element={<AccountingEntry />} />
            <Route path="/accounting-ledger" element={<AccountingLedger />} />
            <Route path="/exceptions" element={<Exceptions />} />
            <Route path="/lifecycle" element={<Lifecycle />} />
            <Route path="/scheme-processor" element={<Navigate to="/" />} />
            <Route path="/executions" element={<Executions />} />
            <Route path="/setup" element={<Setup />} />
            <Route path="/qa-assist" element={<QaAssist />} />
            <Route path="*" element={<Navigate to="/" />} />
          </Routes>
        </main>
      </div>
     </EnvContext.Provider>
    </MeContext.Provider>
  );
}

function LivePill({ env }: { env: EnvList }) {
  const s = env.source;
  const l = env.liveSync;
  const state = !s.configured ? 'off' : !s.reachable ? 'down' : l.enabled ? 'live' : 'idle';
  const text = state === 'off' ? 'No database' : state === 'down' ? 'Database unreachable' : state === 'live' ? 'Live' : 'Live sync off';
  const tip = state === 'down' ? s.problem
    : state === 'live' ? [`every ${l.intervalMinutes} min`, l.lastRun && `last ${fmtTime(l.lastRun)}`, l.nextRun && `next ${fmtTime(l.nextRun)}`, l.waitingFor && `waiting: ${l.waitingFor}`].filter(Boolean).join(' · ')
    : s.database;
  return (
    <span className={`live-pill ${state}`} title={tip ?? undefined}>
      <i />
      {text}
      {state === 'live' && l.lastRun && <small>synced {fmtTime(l.lastRun)}</small>}
      {state === 'live' && l.waitingFor && <small>· {l.waitingFor}</small>}
    </span>
  );
}

/** Brand mark: a ledger line passing through two settled entries. */
function Mark() {
  return (
    <svg width="30" height="30" viewBox="0 0 32 32" aria-hidden="true">
      <rect width="32" height="32" rx="8" fill="var(--accent)" />
      <path d="M6 21 L13 14 L18 18 L26 9" stroke="#fff" strokeWidth="2.6" fill="none" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="13" cy="14" r="2.4" fill="#fff" />
      <circle cx="18" cy="18" r="2.4" fill="#fff" />
    </svg>
  );
}

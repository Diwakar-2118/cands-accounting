import { createContext, useContext, useEffect, useState } from 'react';
import { NavLink, Navigate, Route, Routes } from 'react-router-dom';
import { clearCredentials, get, hasCredentials } from './api';
import { MODULES, Me } from './types';
import Login from './pages/Login';
import Dashboard from './pages/Dashboard';
import ModulePage from './pages/ModulePage';
import Exceptions from './pages/Exceptions';
import Lifecycle from './pages/Lifecycle';
import Executions from './pages/Executions';
import Setup from './pages/Setup';
import QaAssist from './pages/QaAssist';
import SchemeProcessorView from './pages/SchemeProcessorView';

const MeContext = createContext<Me | null>(null);
export const useMe = () => useContext(MeContext);
export const canRun = (me: Me | null) => !!me && me.roles.some((r) => r === 'QA_ANALYST' || r === 'ADMIN');
export const isAdmin = (me: Me | null) => !!me && me.roles.includes('ADMIN');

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

  if (!checked) return null;
  if (!me) return <Login onLogin={refresh} />;

  const groups = Array.from(new Set(MODULES.map((m) => m.group)));
  return (
    <MeContext.Provider value={me}>
      <div className="shell">
        <nav className="side" aria-label="Main">
          <div className="brand">
            <span style={{ color: 'var(--accent)', fontSize: 22 }}>◆</span>
            <div>
              C&amp;S → Accounting
              <small>Validation &amp; Reconciliation</small>
            </div>
          </div>
          <NavLink to="/" end>Dashboard</NavLink>
          <NavLink to="/exceptions">Exceptions</NavLink>
          <NavLink to="/lifecycle">Transaction Lifecycle</NavLink>
          <NavLink to="/scheme-processor">Scheme &amp; Processor Transactions</NavLink>
          {groups.map((g) => (
            <div key={g}>
              <div className="nav-group">{g}</div>
              {MODULES.filter((m) => m.group === g).map((m) => (
                <NavLink key={m.key} to={`/module/${m.key}`}>{m.label}</NavLink>
              ))}
            </div>
          ))}
          <div className="nav-group">Platform</div>
          <NavLink to="/executions">Execution History</NavLink>
          <NavLink to="/setup">Configuration &amp; Dependencies</NavLink>
          <NavLink to="/qa-assist">QA Assist (AI)</NavLink>
        </nav>
        <main className="main">
          <div className="topbar">
            <span />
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
          <Routes>
            <Route path="/" element={<Dashboard />} />
            <Route path="/module/:name" element={<ModulePage />} />
            <Route path="/exceptions" element={<Exceptions />} />
            <Route path="/lifecycle" element={<Lifecycle />} />
            <Route path="/scheme-processor" element={<SchemeProcessorView />} />
            <Route path="/executions" element={<Executions />} />
            <Route path="/setup" element={<Setup />} />
            <Route path="/qa-assist" element={<QaAssist />} />
            <Route path="*" element={<Navigate to="/" />} />
          </Routes>
        </main>
      </div>
    </MeContext.Provider>
  );
}

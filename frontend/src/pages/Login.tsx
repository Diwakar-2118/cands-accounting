import { FormEvent, useState } from 'react';
import { clearCredentials, get, setCredentials } from '../api';

export default function Login({ onLogin }: { onLogin: () => void }) {
  const [user, setUser] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setCredentials(user, password);
    try {
      await get('/api/me');
      onLogin();
    } catch {
      clearCredentials();
      setError('Sign-in failed. Check the user name and password.');
    }
  };

  return (
    <div className="login">
      <form className="card" onSubmit={submit}>
        <h2 style={{ borderBottom: '3px solid var(--accent)', paddingBottom: 8 }}>C&amp;S → Accounting Validation</h2>
        <label>
          User name
          <input value={user} onChange={(e) => setUser(e.target.value)} autoComplete="username" required />
        </label>
        <label>
          Password
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" required />
        </label>
        {error && <div className="error" role="alert">{error}</div>}
        <button className="primary" type="submit" style={{ width: '100%' }}>Sign in</button>
        <p className="muted" style={{ fontSize: 12 }}>Read-only validation platform. Access is role based and audited.</p>
      </form>
    </div>
  );
}

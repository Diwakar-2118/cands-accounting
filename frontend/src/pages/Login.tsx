import { FormEvent, ReactNode, useState } from 'react';
import { clearCredentials, get, setCredentials } from '../api';

/**
 * Brand images are read from frontend/public/brand/ when present (the official files are not in the repository):
 *   toucan-logo.png – full logo (mark + wordmark), shown top left
 *   toucan-mark.png – logo mark only, shown in the centre of the hub
 *   toucan-bird.png – toucan illustration, bottom left (transparent background); toucan-bird.svg is a drawn stand-in
 * Without them a text wordmark is shown and the illustration is left out.
 */
const BRAND = `${import.meta.env.BASE_URL}brand/`;
const REMEMBER_KEY = 'csa.rememberedUser';

const I = {
  user: <path d="M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8Zm-7 8a7 7 0 0 1 14 0" />,
  lock: <><rect x="5" y="10" width="14" height="10" rx="2" /><path d="M8 10V7a4 4 0 0 1 8 0v3M12 14v2" /></>,
  eye: <><path d="M2 12s3.6-6 10-6 10 6 10 6-3.6 6-10 6S2 12 2 12Z" /><circle cx="12" cy="12" r="3" /></>,
  eyeOff: <><path d="M3 3l18 18M10.6 6.1A10.9 10.9 0 0 1 12 6c6.4 0 10 6 10 6a17 17 0 0 1-3.1 3.7M6.6 6.6C3.8 8.3 2 12 2 12s3.6 6 10 6c1.7 0 3.2-.4 4.5-1" /><path d="M9.9 9.9a3 3 0 0 0 4.2 4.2" /></>,
  globe: <><circle cx="12" cy="12" r="9" /><path d="M3 12h18M12 3c2.5 2.5 3.8 5.5 3.8 9s-1.3 6.5-3.8 9c-2.5-2.5-3.8-5.5-3.8-9S9.5 5.5 12 3Z" /></>,
  shield: <><path d="M12 3 4.5 6v5.5c0 4.6 3.2 8.2 7.5 9.5 4.3-1.3 7.5-4.9 7.5-9.5V6L12 3Z" /><path d="m8.8 12 2.2 2.2 4.3-4.4" /></>,
  card: <><rect x="3" y="5" width="15" height="11" rx="2" /><path d="M3 9h15M6 13h3" /><circle cx="18" cy="16" r="3.4" /><path d="m16.6 16 1 1 1.9-1.9" /></>,
  bank: <><path d="M3 9.5 12 4l9 5.5M4.5 20h15M6 10.5v7M10 10.5v7M14 10.5v7M18 10.5v7M3.5 9.5h17" /></>,
  ledger: <><path d="M6 3h8l4 4v14H6z" /><path d="M14 3v4h4M9 11h6M9 14h3" /><rect x="12.5" y="13" width="7" height="8" rx="1" /><path d="M14.5 15.5h3M14.5 18.5h3" /></>,
  rupee: <><circle cx="12" cy="12" r="9" /><path d="M9 7.5h6M9 10.5h6M10 7.5c3.5 0 3.5 6 0 6H9l5 4" /></>,
  recon: <><path d="M5 3h10l4 4v14H5z" /><path d="M8 9h8M8 12h8M8 15h4" /><circle cx="16.5" cy="17.5" r="3" /><path d="m15.2 17.5.9.9 1.7-1.7" /></>,
  chart: <><path d="M3 20h18M5 16l4-5 3 3 5-7" /><path d="M14 7h3v3" /><circle cx="17" cy="17" r="3" /><path d="M17 15.6V17l1 .8" /></>,
  target: <><circle cx="12" cy="12" r="8.5" /><circle cx="12" cy="12" r="5" /><circle cx="12" cy="12" r="1.5" /><path d="m13 11 6-6M16 5h3v3" /></>,
  padlock: <><rect x="5" y="10" width="14" height="11" rx="2" /><path d="M8 10V7a4 4 0 0 1 8 0v3M12 14.5v2.5" /><circle cx="12" cy="14.5" r="1" /></>,
};

function Icon({ d, size = 22 }: { d: ReactNode; size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.6} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      {d}
    </svg>
  );
}

/** An optional brand image: tries each file (.png, then .svg) and shows the fallback when none is there. */
function BrandImg({ file, alt, className, fallback }: { file: string; alt: string; className?: string; fallback?: ReactNode }) {
  const files = [file, file.replace(/\.png$/, '.svg')];
  const [i, setI] = useState(0);
  if (i >= files.length) return <>{fallback ?? null}</>;
  return <img key={files[i]} src={BRAND + files[i]} alt={alt} className={className} onError={() => setI(i + 1)} />;
}

const HUB: { label: string; icon: ReactNode; pos: string }[] = [
  { label: 'Transactions', icon: I.card, pos: 'n' },
  { label: 'Clearing', icon: I.bank, pos: 'ne' },
  { label: 'Accounting', icon: I.ledger, pos: 'se' },
  { label: 'Settlement', icon: I.rupee, pos: 's' },
  { label: 'Reconciliation', icon: I.recon, pos: 'sw' },
  { label: 'Authorization', icon: I.shield, pos: 'nw' },
];

const FEATURES: { a: string; b: string; icon: ReactNode }[] = [
  { a: 'End-to-End', b: 'Validation', icon: I.shield },
  { a: 'Real-time', b: 'Monitoring', icon: I.chart },
  { a: 'Accurate', b: 'Reconciliation', icon: I.target },
  { a: 'Secure', b: '& Reliable', icon: I.padlock },
];

export default function Login({ onLogin }: { onLogin: () => void }) {
  const remembered = localStorage.getItem(REMEMBER_KEY) ?? '';
  const [user, setUser] = useState(remembered);
  const [password, setPassword] = useState('');
  const [remember, setRemember] = useState(remembered !== '');
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setInfo(null);
    setBusy(true);
    const email = user.trim().toLowerCase();
    setCredentials(email, password);
    try {
      await get('/api/me');
      // Only the user name is remembered; the password is never stored.
      if (remember) localStorage.setItem(REMEMBER_KEY, email);
      else localStorage.removeItem(REMEMBER_KEY);
      onLogin();
    } catch {
      clearCredentials();
      setError('That email and password did not match. Try again.');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="tp-login">
      <aside className="tp-left">
        <div className="tp-logo">
          <BrandImg file="toucan-logo.png" alt="Toucan Payments" className="tp-logo-img"
            fallback={<div className="tp-wordmark"><b>toucan</b><span>PAYMENTS</span></div>} />
        </div>
        <h1>
          Smarter <em>Payments.</em>
          <br />
          Stronger <em>Reconciliation.</em>
        </h1>
        <p className="tp-lead">
          Intelligent C&amp;S to Accounting validation platform for complete transaction visibility, reconciliation and
          settlement assurance.
        </p>

        <div className="tp-hub" aria-hidden="true">
          <svg className="tp-hub-lines" viewBox="0 0 400 440">
            <circle cx="200" cy="220" r="150" />
            <circle cx="200" cy="220" r="105" />
            {[[200, 70], [330, 145], [330, 295], [200, 370], [70, 295], [70, 145]].map(([x, y]) => (
              <line key={`${x}-${y}`} x1="200" y1="220" x2={x} y2={y} />
            ))}
          </svg>
          <div className="tp-hub-center">
            <BrandImg file="toucan-mark.png" alt="" className="tp-hub-mark" fallback={<span className="tp-hub-mono">t</span>} />
          </div>
          {HUB.map((h) => (
            <div key={h.label} className={`tp-node ${h.pos}`}>
              <Icon d={h.icon} size={30} />
              <span>{h.label}</span>
            </div>
          ))}
        </div>

        <BrandImg file="toucan-bird.png" alt="" className="tp-bird" />

        <div className="tp-features">
          {FEATURES.map((f) => (
            <div key={f.a}>
              <Icon d={f.icon} size={30} />
              <span><b>{f.a}</b><br />{f.b}</span>
            </div>
          ))}
        </div>
        <div className="tp-copy">© {new Date().getFullYear()} Toucan Payments. All rights reserved.</div>
      </aside>

      <main className="tp-right">
        <div className="tp-lang" title="Only English is available">
          <Icon d={I.globe} size={18} />
          <select aria-label="Language" defaultValue="en"><option value="en">English</option></select>
        </div>
        <form onSubmit={submit} className="tp-form">
          <h2>Welcome Back!</h2>
          <p className="tp-sub">Sign in to access your QA Dashboard</p>

          <label htmlFor="tp-user">Corporate Email</label>
          <div className="tp-field">
            <Icon d={I.user} />
            <input id="tp-user" type="email" inputMode="email" value={user} onChange={(e) => setUser(e.target.value)} placeholder="name@company.com"
              autoComplete="username" autoFocus={!remembered} required />
          </div>

          <label htmlFor="tp-pass">Password</label>
          <div className="tp-field">
            <Icon d={I.lock} />
            <input id="tp-pass" type={show ? 'text' : 'password'} value={password} onChange={(e) => setPassword(e.target.value)}
              placeholder="Enter your password" autoComplete="current-password" autoFocus={!!remembered} required />
            <button type="button" className="tp-eye" onClick={() => setShow(!show)} aria-label={show ? 'Hide password' : 'Show password'}>
              <Icon d={show ? I.eyeOff : I.eye} />
            </button>
          </div>

          <div className="tp-row">
            <label className="tp-remember">
              <input type="checkbox" checked={remember} onChange={(e) => setRemember(e.target.checked)} />
              Remember Me
            </label>
            <button type="button" className="tp-forgot" onClick={() => { setError(null); setInfo('Passwords are reset by your platform administrator – contact them to get a new one.'); }}>
              Forgot Password?
            </button>
          </div>

          {error && <div className="tp-msg bad" role="alert">{error}</div>}
          {info && <div className="tp-msg">{info}</div>}

          <button className="tp-submit" type="submit" disabled={busy}>{busy ? 'Signing in…' : 'Sign In'}</button>

        </form>
        <div className="tp-secure"><Icon d={I.shield} size={18} />Your data is protected with enterprise-grade security</div>
      </main>
    </div>
  );
}

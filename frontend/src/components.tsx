import { ReactNode, useCallback, useEffect, useState } from 'react';
import { get } from './api';
import { barWidth, groupDigits, humanize, statusIcon, statusTone } from './format';

export function useApi<T>(path: string | null, deps: unknown[] = []) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const load = useCallback(() => {
    if (!path) return;
    setLoading(true);
    setError(null);
    get<T>(path)
      .then(setData)
      .catch((e: Error) => setError(e.message))
      .finally(() => setLoading(false));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [path, ...deps]);
  useEffect(load, [load]);
  return { data, error, loading, reload: load };
}

export function Status({ value }: { value: string | null | undefined }) {
  const tone = statusTone(value);
  return (
    <span className={`badge ${tone}`} title={value ?? ''}>
      <span aria-hidden>{statusIcon(tone)}</span>
      {value ? humanize(value) : 'Not run'}
    </span>
  );
}

export function Card({ title, sub, actions, children }: { title: ReactNode; sub?: ReactNode; actions?: ReactNode; children: ReactNode }) {
  return (
    <section className="card">
      <h2>
        <span>
          {title} {sub && <span className="sub">{sub}</span>}
        </span>
        {actions}
      </h2>
      {children}
    </section>
  );
}

export type KpiValue = { value: unknown; moduleStatus?: string; reason?: string } | null | undefined;

/** A KPI tile. A missing value is shown as "—" with the reason – never as zero. */
export function Kpi({ label, kpi, alertWhenPositive }: { label: string; kpi: KpiValue; alertWhenPositive?: boolean }) {
  const v = kpi?.value;
  const shown =
    v === null || v === undefined
      ? '—'
      : typeof v === 'object'
        ? Object.entries(v as Record<string, unknown>).map(([k, x]) => `${k} ${groupDigits(String(x))}`).join(' · ')
        : groupDigits(String(v));
  const alert = alertWhenPositive && typeof v === 'number' && v > 0;
  return (
    <div className={`kpi${alert ? ' alert' : ''}`} title={kpi?.moduleStatus ? `Module status: ${kpi.moduleStatus}` : undefined}>
      <div className="label">{label}</div>
      <div className="value" style={typeof v === 'object' && v ? { fontSize: 15 } : undefined}>{shown}</div>
      {(v === null || v === undefined) && <div className="reason">{kpi?.reason ?? 'Module not run or not configured'}</div>}
      {kpi?.moduleStatus && v !== null && v !== undefined && kpi.moduleStatus !== 'SUCCESS' && (
        <div className="reason">Module: {humanize(kpi.moduleStatus)}</div>
      )}
    </div>
  );
}

/** Single-hue magnitude bars with direct value labels; hover shows the exact value. */
export function Bars({ data, unit }: { data: Record<string, number> | null | undefined; unit?: string }) {
  if (!data || Object.keys(data).length === 0) return <p className="muted">No data in this execution.</p>;
  const entries = Object.entries(data).sort((a, b) => b[1] - a[1]);
  const max = Math.max(...entries.map(([, v]) => v));
  return (
    <div className="bars" role="table">
      {entries.map(([k, v]) => (
        <div className="bar-row" role="row" key={k} title={`${k}: ${groupDigits(v)}${unit ? ' ' + unit : ''}`}>
          <span role="cell">{k}</span>
          <span className="bar-track" role="cell">
            <span className="bar-fill" style={{ width: barWidth(v, max), display: 'block' }} />
          </span>
          <span role="cell" className="num">{groupDigits(v)}</span>
        </div>
      ))}
    </div>
  );
}

export function ErrorBox({ error }: { error: string | null }) {
  return error ? <div className="error" role="alert">{error}</div> : null;
}

export function Empty({ children }: { children: ReactNode }) {
  return <p className="muted">{children}</p>;
}

export function Issues({ items }: { items?: string[] }) {
  if (!items || items.length === 0) return <span className="badge good">✓ OK</span>;
  return (
    <ul className="issues">
      {items.map((i) => (
        <li key={i}>{i}</li>
      ))}
    </ul>
  );
}

export function Bool({ value }: { value: boolean | null | undefined }) {
  if (value === null || value === undefined) return <span className="muted">—</span>;
  return value ? <span className="badge good">✓ Yes</span> : <span className="badge bad">✕ No</span>;
}

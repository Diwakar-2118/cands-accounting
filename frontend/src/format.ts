// Pure formatting helpers (unit-tested). Amounts arrive from the API as decimal strings and are never parsed to
// floating point for arithmetic; grouping is done on the string itself.

export function groupDigits(amount: string | number | null | undefined): string {
  if (amount === null || amount === undefined || amount === '') return '—';
  const s = String(amount);
  const m = /^(-?)(\d+)(\.\d+)?(.*)$/.exec(s);
  if (!m) return s;
  const [, sign, int, frac = '', rest] = m;
  return sign + int.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + frac + rest;
}

export function humanize(key: string): string {
  return key
    .replace(/_/g, ' ')
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .toLowerCase()
    .replace(/^./, (c) => c.toUpperCase());
}

export type Tone = 'good' | 'warn' | 'bad' | 'muted';

export function statusTone(status: string | null | undefined): Tone {
  switch (status) {
    case 'SUCCESS':
    case 'PASS':
    case 'SATISFIED':
    case 'MATCHED':
    case 'PASSED':
      return 'good';
    case 'COMPLETED_WITH_FAILURES':
    case 'PARTIAL':
    case 'MEDIUM':
    case 'LOW':
      return 'warn';
    case 'FAILED':
    case 'FAIL':
    case 'ERROR':
    case 'CRITICAL':
    case 'HIGH':
    case 'MISSING':
      return 'bad';
    default:
      return 'muted';
  }
}

export function statusIcon(tone: Tone): string {
  return tone === 'good' ? '✓' : tone === 'warn' ? '!' : tone === 'bad' ? '✕' : '◐';
}

/** Share of `value` in `max` as a CSS width (0–100%), safe for zero / missing max. */
export function barWidth(value: number, max: number): string {
  if (!max || max <= 0 || !Number.isFinite(value)) return '0%';
  return `${Math.max(0, Math.min(100, (value / max) * 100)).toFixed(1)}%`;
}

/** Indian Standard Time for everything shown on screen (the server sends UTC instants). */
export const DISPLAY_ZONE = 'Asia/Kolkata';

function istParts(d: Date): Record<string, string> {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone: DISPLAY_ZONE, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }).formatToParts(d);
  return Object.fromEntries(parts.map((p) => [p.type, p.value]));
}

/** "2026-12-02 22:47 IST" – instants are converted to Indian time, never shown in the browser's own zone. */
export function fmtDateTime(iso: string | null | undefined): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const p = istParts(d);
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute} IST`;
}

/** "14:05 IST" */
export function fmtTime(iso: string | null | undefined): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const p = istParts(d);
  return `${p.hour}:${p.minute} IST`;
}

/** Calendar date (yyyy-MM-dd) in India, `daysBack` days before now – the default business date. */
export function istDate(daysBack = 0, now: Date = new Date()): string {
  const p = istParts(new Date(now.getTime() - daysBack * 86_400_000));
  return `${p.year}-${p.month}-${p.day}`;
}

// Thin API client. Credentials live in sessionStorage only for the browser tab (HTTP Basic, stateless backend).
const KEY = 'csa.auth';

export function setCredentials(user: string, password: string) {
  sessionStorage.setItem(KEY, btoa(`${user}:${password}`));
}

export function clearCredentials() {
  sessionStorage.removeItem(KEY);
}

export function hasCredentials() {
  return sessionStorage.getItem(KEY) !== null;
}

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

function headers(extra: Record<string, string> = {}): Record<string, string> {
  const auth = sessionStorage.getItem(KEY);
  return { Accept: 'application/json', ...(auth ? { Authorization: `Basic ${auth}` } : {}), ...extra };
}

async function handle<T>(res: Response): Promise<T> {
  if (res.status === 401) {
    clearCredentials();
    throw new ApiError(401, 'Not signed in');
  }
  if (!res.ok) {
    let msg = `${res.status} ${res.statusText}`;
    try {
      const body = await res.json();
      msg = body.message || body.error || msg;
    } catch {
      /* not json */
    }
    throw new ApiError(res.status, msg);
  }
  const type = res.headers.get('content-type') || '';
  return (type.includes('json') ? res.json() : res.text()) as Promise<T>;
}

export async function get<T>(path: string): Promise<T> {
  return handle<T>(await fetch(path, { headers: headers() }));
}

export async function send<T>(method: 'POST' | 'PATCH' | 'PUT', path: string, body: unknown): Promise<T> {
  return handle<T>(
    await fetch(path, { method, headers: headers({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) }),
  );
}

/** Downloads a protected file (exports) through fetch so the Authorization header is sent. */
export async function download(path: string, fileName: string) {
  const res = await fetch(path, { headers: headers({ Accept: '*/*' }) });
  if (!res.ok) throw new ApiError(res.status, `Download failed: ${res.status}`);
  const url = URL.createObjectURL(await res.blob());
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  a.click();
  URL.revokeObjectURL(url);
}

export function qs(params: Record<string, string | number | undefined | null>) {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => {
    if (v !== undefined && v !== null && v !== '') p.set(k, String(v));
  });
  const s = p.toString();
  return s ? `?${s}` : '';
}

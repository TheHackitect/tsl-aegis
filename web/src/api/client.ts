const STORAGE_SERVER_URL = 'tsl_aegis_server_url';
const STORAGE_ACCESS = 'tsl_aegis_access_token';
const STORAGE_REFRESH = 'tsl_aegis_refresh_token';

export function getServerBaseUrl(): string {
  const saved = localStorage.getItem(STORAGE_SERVER_URL);
  if (saved) return saved.replace(/\/+$/, '');
  if (window.location.protocol === 'http:' || window.location.protocol === 'https:') {
    return window.location.origin;
  }
  return 'http://127.0.0.1:8440';
}

export function setServerBaseUrl(url: string) {
  const clean = url.trim().replace(/\/+$/, '');
  if (clean) localStorage.setItem(STORAGE_SERVER_URL, clean);
  else localStorage.removeItem(STORAGE_SERVER_URL);
}

export function getAccessToken(): string | null {
  return localStorage.getItem(STORAGE_ACCESS);
}

export function setTokens(access: string, refresh: string) {
  localStorage.setItem(STORAGE_ACCESS, access);
  localStorage.setItem(STORAGE_REFRESH, refresh);
}

export function clearTokens() {
  localStorage.removeItem(STORAGE_ACCESS);
  localStorage.removeItem(STORAGE_REFRESH);
}

async function tryRefresh(): Promise<boolean> {
  const refresh = localStorage.getItem(STORAGE_REFRESH);
  if (!refresh) return false;
  try {
    const res = await fetch(`${getServerBaseUrl()}/api/v1/auth/refresh`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refresh_token: refresh }),
    });
    if (!res.ok) {
      clearTokens();
      return false;
    }
    const data = await res.json();
    setTokens(data.access_token, data.refresh_token);
    return true;
  } catch {
    return false;
  }
}

export async function apiFetch<T = any>(path: string, init: RequestInit = {}, retry = true): Promise<T> {
  const headers = new Headers(init.headers || {});
  if (!headers.has('Content-Type') && init.body) {
    headers.set('Content-Type', 'application/json');
  }
  const token = getAccessToken();
  if (token) headers.set('Authorization', `Bearer ${token}`);

  const res = await fetch(`${getServerBaseUrl()}${path}`, { ...init, headers });
  if (res.status === 401 && retry && !path.includes('/auth/')) {
    const refreshed = await tryRefresh();
    if (refreshed) return apiFetch<T>(path, init, false);
  }
  const text = await res.text();
  let json: any = {};
  try {
    json = text ? JSON.parse(text) : {};
  } catch {
    json = { error: text };
  }
  if (!res.ok) {
    throw new Error(json.error || `Request failed (${res.status})`);
  }
  return json as T;
}

export interface WSEnvelope {
  type: string;
  device_id?: string;
  session_id?: string;
  timestamp: number;
  payload?: any;
}

export class AdminSocket {
  private ws: WebSocket | null = null;
  private stopped = false;
  private listeners = new Set<(env: WSEnvelope) => void>();

  connect() {
    this.stopped = false;
    const token = getAccessToken();
    if (!token) return;
    const base = getServerBaseUrl().replace(/^http/, 'ws');
    const url = `${base}/ws/admin?token=${encodeURIComponent(token)}`;
    try {
      this.ws = new WebSocket(url);
      this.ws.onmessage = (ev) => {
        try {
          const parsed = JSON.parse(ev.data) as WSEnvelope;
          this.listeners.forEach((fn) => fn(parsed));
        } catch {
          // ignore malformed frames
        }
      };
      this.ws.onclose = () => {
        if (!this.stopped) {
          setTimeout(() => this.connect(), 3500);
        }
      };
    } catch {
      if (!this.stopped) setTimeout(() => this.connect(), 4000);
    }
  }

  send(env: Omit<WSEnvelope, 'timestamp'>) {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ ...env, timestamp: Date.now() }));
    }
  }

  subscribe(fn: (env: WSEnvelope) => void) {
    this.listeners.add(fn);
    return () => {
      this.listeners.delete(fn);
    };
  }

  disconnect() {
    this.stopped = true;
    this.ws?.close();
    this.ws = null;
  }
}

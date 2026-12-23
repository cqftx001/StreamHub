import type { AccessToken, ApiEnvelope } from './types';

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
}

interface Options {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE';
  body?: unknown;
  signal?: AbortSignal;
}

// The access token lives in this module only: never in localStorage, never in a cookie we write.
let accessToken: string | null = null;
let refreshing: Promise<void> | null = null;
let onSessionLost: () => void = () => {};
let onAccountChanged: () => void = () => {};

export function setSessionHandlers(handlers: { lost: () => void; accountChanged: () => void }) {
  onSessionLost = handlers.lost;
  onAccountChanged = handlers.accountChanged;
}

function accountOf(token: string): string | null {
  try {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    return JSON.parse(atob(payload)).sub ?? null;
  } catch {
    return null;
  }
}

// The backend accepts only the newest access token of a session, so a refresh in one tab cuts off the
// others. Tabs hand each other the new token instead of refreshing in turns. Messages stay in memory.
const tabs = new BroadcastChannel('streamhub-session');

tabs.onmessage = ({ data }: MessageEvent<string | null>) => {
  // A page showing the login form ignores it; one that is restoring its session can use it.
  if (accessToken === null && !refreshing) return;
  if (data === null) {
    accessToken = null;
    onSessionLost();
    return;
  }
  adopt(data);
};

/** Another tab may have signed in as someone else: the cookie is shared, this page's data is not. */
function adopt(token: string) {
  const previous = accessToken;
  accessToken = token;
  if (previous && accountOf(previous) !== accountOf(token)) onAccountChanged();
}

/** After signing in (token) or out (null). Other tabs follow. */
export function setAccessToken(token: string | null) {
  accessToken = token;
  tabs.postMessage(token);
}

async function send<T>(path: string, options: Options, token: string | null): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api/v1${path}`, {
      method: options.method ?? 'GET',
      signal: options.signal,
      headers: {
        ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
    });
  } catch (failure) {
    if (options.signal?.aborted) throw failure;
    throw new ApiError(0, 'NETWORK', 'Network error');
  }
  // A dead backend makes the proxy answer with an empty or HTML body.
  const envelope = (await response.json().catch(() => null)) as ApiEnvelope<T> | null;
  if (!response.ok || envelope?.code !== '0000') {
    throw new ApiError(response.status, envelope?.code ?? 'UNKNOWN', envelope?.message ?? response.statusText);
  }
  return envelope.data;
}

async function rotate(stale: string | null): Promise<void> {
  // Another tab refreshed while this one waited for the lock.
  if (accessToken !== stale) return;
  const issued = await send<AccessToken>('/auth/refresh', { method: 'POST' }, null);
  adopt(issued.accessToken);
  tabs.postMessage(issued.accessToken);
}

/**
 * Exchanges the refresh cookie for a new access token.
 *
 * A refresh token works once, and presenting a used one revokes the whole session (AUTH_1005). So
 * refreshes must never overlap: `refreshing` merges callers in this tab, the Web Lock queues other tabs.
 */
export function refreshSession(): Promise<void> {
  const stale = accessToken;
  refreshing ??= (
    globalThis.navigator?.locks
      ? navigator.locks.request('streamhub-refresh', () => rotate(stale))
      : rotate(stale)
  ).finally(() => {
    refreshing = null;
  });
  return refreshing;
}

/**
 * Calls the API. A 401 means the token expired or another tab replaced it: get the newest one and try
 * again. Two retries, because another tab can replace the token between a refresh and the retry.
 */
export async function request<T>(path: string, options: Options = {}): Promise<T> {
  for (let retriesLeft = 2; ; retriesLeft--) {
    const used = accessToken;
    try {
      return await send<T>(path, options, used);
    } catch (failure) {
      const expired = failure instanceof ApiError && failure.status === 401 && used !== null;
      if (!expired || retriesLeft === 0) throw failure;
    }
    // Already replaced while this call was in flight: just use the new token.
    if (accessToken !== used) continue;
    try {
      await refreshSession();
    } catch (failure) {
      // Only a rejected refresh token ends the session. A network error or a 503 does not.
      if (failure instanceof ApiError && failure.status === 401) {
        accessToken = null;
        onSessionLost();
      }
      throw failure;
    }
  }
}

/** Login and register: a 401 here means wrong credentials, not an expired token. */
export function requestAnonymous<T>(path: string, body: unknown): Promise<T> {
  return send<T>(path, { method: 'POST', body }, null);
}

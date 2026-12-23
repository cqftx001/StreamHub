import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { ApiError, refreshSession, request, setAccessToken, setSessionHandlers } from './client';

const token = (sub: string, n: number) => `h.${btoa(JSON.stringify({ sub, n }))}.s`;
const ok = (data: unknown) => Response.json({ code: '0000', message: 'Success', data });
const fail = (status: number, code: string) => Response.json({ code, message: code, data: null }, { status });

const fetchMock = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();
const lost = vi.fn();
const accountChanged = vi.fn();
const calls = (path: string) => fetchMock.mock.calls.filter(([url]) => url === `/api/v1${path}`);
const bearer = (init: RequestInit) => (init.headers as Record<string, string>).Authorization;

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock);
  setSessionHandlers({ lost, accountChanged });
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.resetAllMocks();
  setAccessToken(null);
});

/** Accepts only `valid`; /auth/refresh issues `issued` and makes it the valid one. */
function backend(issued: string) {
  let valid = 'none';
  fetchMock.mockImplementation(async (url, init) => {
    if (url === '/api/v1/auth/refresh') {
      valid = issued;
      return ok({ tokenType: 'Bearer', accessToken: issued, expiresIn: 900 });
    }
    return bearer(init) === `Bearer ${valid}` ? ok(url) : fail(401, 'AUTH_1007');
  });
}

test('concurrent 401s share one refresh and every call is retried with the new token', async () => {
  setAccessToken(token('7', 1));
  backend(token('7', 2));
  const results = await Promise.all([request('/a'), request('/b'), request('/c')]);
  expect(results).toEqual(['/api/v1/a', '/api/v1/b', '/api/v1/c']);
  expect(calls('/auth/refresh')).toHaveLength(1);
  expect(accountChanged).not.toHaveBeenCalled();
});

test('a 401 that arrives after another call refreshed only retries', async () => {
  setAccessToken(token('7', 1));
  let releaseSlow = () => {};
  const slow = new Promise<void>((resolve) => { releaseSlow = resolve; });
  backend(token('7', 2));
  const answer = fetchMock.getMockImplementation()!;
  fetchMock.mockImplementation(async (url, init) => {
    const response = await answer(url, init);
    if (url === '/api/v1/slow' && calls('/slow').length === 1) await slow;
    return response;
  });
  const pending = request('/slow');
  await request('/fast');
  releaseSlow();
  await expect(pending).resolves.toBe('/api/v1/slow');
  expect(calls('/auth/refresh')).toHaveLength(1);
});

test('a rejected refresh token ends the session, without a second refresh', async () => {
  setAccessToken(token('7', 1));
  fetchMock.mockImplementation(async (url) => fail(401, url.endsWith('refresh') ? 'AUTH_1004' : 'AUTH_1007'));
  await expect(request('/a')).rejects.toMatchObject({ code: 'AUTH_1004' });
  expect(lost).toHaveBeenCalledOnce();
  expect(calls('/auth/refresh')).toHaveLength(1);
});

test('an unavailable backend during refresh does not sign the user out', async () => {
  setAccessToken(token('7', 1));
  fetchMock.mockImplementation(async (url) =>
    url.endsWith('refresh') ? fail(503, 'AUTH_1008') : fail(401, 'AUTH_1007'));
  await expect(request('/a')).rejects.toBeInstanceOf(ApiError);
  expect(lost).not.toHaveBeenCalled();
});

test('a call that keeps getting 401 fails after two retries instead of looping', async () => {
  setAccessToken(token('7', 1));
  fetchMock.mockImplementation(async (url) =>
    url.endsWith('refresh') ? ok({ accessToken: token('7', 2) }) : fail(401, 'AUTH_1007'));
  await expect(request('/a')).rejects.toMatchObject({ status: 401 });
  expect(calls('/a')).toHaveLength(3);
});

test('a refresh that returns another account is reported', async () => {
  setAccessToken(token('7', 1));
  backend(token('8', 1));
  await refreshSession();
  expect(accountChanged).toHaveBeenCalledOnce();
});

test('a non-JSON answer from the proxy becomes an ApiError', async () => {
  fetchMock.mockResolvedValue(new Response('', { status: 502 }));
  await expect(request('/a')).rejects.toMatchObject({ status: 502, code: 'UNKNOWN' });
});

test('tabs share the new token, and signing out in one signs out the others', async () => {
  const otherTab = new BroadcastChannel('streamhub-session');
  const heard: unknown[] = [];
  otherTab.onmessage = ({ data }) => heard.push(data);
  setAccessToken(token('7', 1));
  backend(token('7', 2));
  await request('/a');
  await vi.waitFor(() => expect(heard).toEqual([token('7', 1), token('7', 2)]));

  // A token from another tab is used as is, without a refresh here.
  otherTab.postMessage(token('7', 3));
  fetchMock.mockImplementation(async (_url, init) => ok(bearer(init)));
  await vi.waitFor(async () => expect(await request('/b')).toBe(`Bearer ${token('7', 3)}`));
  expect(calls('/auth/refresh')).toHaveLength(1);

  otherTab.postMessage(null);
  await vi.waitFor(() => expect(lost).toHaveBeenCalledOnce());
  otherTab.close();
});

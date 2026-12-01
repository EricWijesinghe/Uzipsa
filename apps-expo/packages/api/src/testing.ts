import { createApi } from './client';
import { memoryKeyStore, Session } from './session';

export interface FakeCall {
  method: string;
  path: string;
  query: string;
  body: unknown;
  headers: Headers;
}

type Route = (call: FakeCall) => { status?: number; body?: unknown; headers?: Record<string, string> } | undefined;

/**
 * An API over a fake server for screen tests: `route` answers each call (undefined -> 404), every call is recorded.
 * No network, no mocking library.
 */
export function fakeApi(route: Route, namespace: 'customer' | 'console' | 'team' = 'customer') {
  const calls: FakeCall[] = [];
  const fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const req = input instanceof Request ? input : new Request(input, init);
    const url = new URL(req.url);
    const json = req.headers.get('Content-Type')?.startsWith('application/json');
    const text = json ? await req.text() : '';
    const call = {
      method: req.method,
      path: url.pathname,
      query: url.search,
      body: text ? JSON.parse(text) : undefined,
      headers: req.headers,
    };
    calls.push(call);
    const answer = route(call) ?? { status: 404, body: { error: { code: 'not_found' } } };
    return new Response(answer.body === undefined ? null : JSON.stringify(answer.body), {
      status: answer.status ?? 200,
      headers: { 'Content-Type': 'application/json', ...answer.headers },
    });
  }) as typeof globalThis.fetch;
  const store = memoryKeyStore();
  const api = createApi({ baseUrl: 'https://api.test', session: new Session(store, namespace), fetch });
  return { api, calls, store };
}

/**
 * The server's refresh rules for tests: each refresh token works once and is replaced (rotation); sending a used one
 * again revokes the whole family, as `reject_reuse` does, after which every token of it is refused.
 */
export function rotatingTokens(role = 'customer', subject = 's1') {
  let n = 0;
  let current = 'r0';
  const used = new Set<string>();
  const issued = new Set<string>();
  const state = { revoked: false, refreshes: 0 };
  return {
    state,
    /** Access tokens stay valid until they expire (stateless), unless the family was revoked. */
    accepts: (auth: string | null) => !state.revoked && auth !== null && issued.has(auth),
    refresh(token: unknown): { status: number; body: unknown } {
      if (state.revoked || typeof token !== 'string') return { status: 401, body: { error: { code: 'unauthorized' } } };
      if (token !== current) {
        if (used.has(token)) state.revoked = true;
        return { status: 401, body: { error: { code: 'unauthorized' } } };
      }
      used.add(token);
      n += 1;
      state.refreshes += 1;
      current = `r${n}`;
      issued.add(`Bearer a${n}`);
      return { status: 200, body: { access_token: `a${n}`, refresh_token: current, role, subject } };
    },
  };
}

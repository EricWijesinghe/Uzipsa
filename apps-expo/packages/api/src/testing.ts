import { createApi } from './client';
import { memoryKeyStore, Session } from './session';

export interface FakeCall {
  method: string;
  path: string;
  query: string;
  body: unknown;
  headers: Headers;
}

type Route = (call: FakeCall) => { status?: number; body?: unknown } | undefined;

/**
 * An API over a fake server for screen tests: `route` answers each call (undefined -> 404), every call is recorded.
 * No network, no mocking library.
 */
export function fakeApi(route: Route, namespace: 'customer' | 'console' = 'customer') {
  const calls: FakeCall[] = [];
  const fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const req = input instanceof Request ? input : new Request(input, init);
    const url = new URL(req.url);
    const text = await req.text();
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
      headers: { 'Content-Type': 'application/json' },
    });
  }) as typeof globalThis.fetch;
  const store = memoryKeyStore();
  const api = createApi({ baseUrl: 'https://api.test', session: new Session(store, namespace), fetch });
  return { api, calls, store };
}

import { describe, expect, it } from '@jest/globals';

import { logout, staffLogin, staffStepUp } from '../src/auth';
import { createApi, localLock, unwrap, type LockFn } from '../src/client';
import { ApiError } from '../src/errors';
import { memoryKeyStore, Session, type KeyStore } from '../src/session';
import { rotatingTokens } from '../src/testing';

const BASE = 'https://api.test';
const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
const seed = { 'customer.refresh': 'r0', 'customer.role': 'customer', 'customer.subject': 's1' };
const tick = (ms = 5) => new Promise((r) => setTimeout(r, ms));

interface Seen {
  path: string;
  auth: string | null;
  stepUp: string | null;
  body: { refresh_token?: string } | undefined;
}

/** A fetch over `rotatingTokens`: refresh rotates and revokes on reuse, `/v1/me` needs a live access token. */
function server(delayMs = 5) {
  const tokens = rotatingTokens();
  const seen: Seen[] = [];
  const fetch = (async (input: RequestInfo | URL) => {
    const req = input as Request;
    const path = new URL(req.url).pathname;
    const text = await req.text();
    const body = text ? (JSON.parse(text) as Seen['body']) : undefined;
    seen.push({ path, auth: req.headers.get('Authorization'), stepUp: req.headers.get('X-Step-Up'), body });
    await tick(delayMs);
    if (path === '/v1/auth/refresh') {
      const r = tokens.refresh(body?.refresh_token);
      return json(r.status, r.body);
    }
    if (path === '/v1/auth/logout') return json(200, {});
    return tokens.accepts(req.headers.get('Authorization')) ? json(200, { ok: true }) : json(401, {});
  }) as typeof globalThis.fetch;
  return { tokens, seen, fetch };
}

/** Two app instances (two browser tabs) over one storage, both holding only the stored refresh token. */
async function twoTabs(lock?: LockFn) {
  const store = memoryKeyStore(seed);
  const srv = server();
  const tab = async () => {
    const session = new Session(store, 'customer');
    await session.restore();
    return createApi({ baseUrl: BASE, session, fetch: srv.fetch, ...(lock ? { lock } : {}) });
  };
  return { store, srv, a: await tab(), b: await tab() };
}

describe('refresh across tabs', () => {
  it('two tabs refreshing at once never send the same refresh token twice', async () => {
    const { store, srv, a, b } = await twoTabs(localLock);
    await expect(Promise.all([unwrap(a.client.GET('/v1/me')), unwrap(b.client.GET('/v1/me'))])).resolves.toEqual([
      { ok: true },
      { ok: true },
    ]);
    expect(srv.tokens.state.revoked).toBe(false);
    const sent = srv.seen.filter((c) => c.path === '/v1/auth/refresh').map((c) => c.body?.refresh_token);
    expect(new Set(sent).size).toBe(sent.length);
    expect(store.data.get('customer.refresh')).toBe(`r${srv.tokens.state.refreshes}`);
    expect(a.session.snapshot().signedIn && b.session.snapshot().signedIn).toBe(true);
  });

  it('without the lock the server catches the same race as token reuse (the case the lock prevents)', async () => {
    const { srv, a, b } = await twoTabs((_name, fn) => fn());
    await Promise.allSettled([unwrap(a.client.GET('/v1/me')), unwrap(b.client.GET('/v1/me'))]);
    expect(srv.tokens.state.revoked).toBe(true);
  });

  it('the default lock also serialises two instances in one process', async () => {
    const { srv, a, b } = await twoTabs();
    await Promise.all([unwrap(a.client.GET('/v1/me')), unwrap(b.client.GET('/v1/me'))]);
    expect(srv.tokens.state.revoked).toBe(false);
  });

  it('a refresh sends neither the expired bearer nor the step-up token', async () => {
    const { srv, a } = await twoTabs(localLock);
    a.setStepUp('su1', 5);
    await unwrap(a.client.GET('/v1/me'));
    expect(srv.seen.find((c) => c.path === '/v1/auth/refresh')).toMatchObject({ auth: null, stepUp: null });
    expect(srv.seen.at(-1)).toMatchObject({ path: '/v1/me', stepUp: 'su1' });
  });
});

describe('sign-out and refresh', () => {
  it('logout during a refresh waits for it and sends the rotated token, so the server sees no reuse', async () => {
    const { store, srv, a } = await twoTabs(localLock);
    const call = unwrap(a.client.GET('/v1/me')).catch((e: unknown) => e);
    await tick(1); // the refresh is in flight
    await logout(a);
    await call;
    expect(srv.tokens.state.revoked).toBe(false);
    expect(srv.seen.find((c) => c.path === '/v1/auth/logout')?.body).toEqual({ refresh_token: 'r1' });
    expect(a.session.snapshot().signedIn).toBe(false);
    expect(store.data.size).toBe(0);
  });

  it('a refresh that started before a sign-out cannot sign the user back in', async () => {
    const { store, a } = await twoTabs(localLock);
    const call = unwrap(a.client.GET('/v1/me')).catch((e: unknown) => e);
    await tick(1);
    await a.session.clear(); // e.g. another tab signed out and its storage event arrived
    await call;
    expect(a.session.snapshot().signedIn).toBe(false);
    expect(store.data.size).toBe(0);
  });

  it('follows another tab through the storage event', async () => {
    const data = new Map(Object.entries(seed));
    const listeners: ((key: string | null) => void)[] = [];
    const store: KeyStore = {
      get: async (k) => data.get(k) ?? null,
      set: async (k, v) => void data.set(k, v),
      remove: async (k) => void data.delete(k),
      watch: (cb) => void listeners.push(cb),
    };
    const session = new Session(store, 'customer');
    await session.restore();
    await session.save({ access_token: 'a1', refresh_token: 'r1', role: 'customer', subject: 's1' });
    data.set('customer.refresh', 'r2'); // the other tab rotated
    listeners.forEach((l) => l('customer.refresh'));
    await tick(1);
    expect(session.refreshToken).toBe('r2');
    expect(session.accessToken).toBe('a1'); // a rotation keeps this tab's access token
    data.clear(); // the other tab signed out
    listeners.forEach((l) => l('customer.refresh'));
    await tick(1);
    expect(session.snapshot().signedIn).toBe(false);
    expect(session.accessToken).toBeNull();
  });
});

describe('answers that are not tokens', () => {
  it('a staff login answering {mfa_required} is an error, not a sign-in', async () => {
    const store = memoryKeyStore();
    const session = new Session(store, 'console');
    const fetch = (async () => json(200, { mfa_required: true, mfa_token: 'm1' })) as typeof globalThis.fetch;
    const api = createApi({ baseUrl: BASE, session, fetch });
    await expect(staffLogin(api, 'a@b.kr', 'pw')).rejects.toEqual(new ApiError(200, 'bad_response'));
    expect(session.snapshot().signedIn).toBe(false);
    expect(store.data.size).toBe(0);
  });

  it('a refresh answering a wrong shape stores nothing', async () => {
    const store = memoryKeyStore(seed);
    const session = new Session(store, 'customer');
    await session.restore();
    const fetch = (async (input: RequestInfo | URL) =>
      new URL((input as Request).url).pathname === '/v1/auth/refresh'
        ? json(200, { access_token: 'a1' })
        : json(401, {})) as typeof globalThis.fetch;
    const api = createApi({ baseUrl: BASE, session, fetch, lock: localLock });
    await expect(unwrap(api.client.GET('/v1/me'))).rejects.toEqual(new ApiError(200, 'bad_response'));
    expect(store.data.get('customer.refresh')).toBe('r0');
  });

  it('a step-up answer without a token is refused', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    await session.save({ access_token: 'a0', refresh_token: 'r0', role: 'staff_admin', subject: 'u1' });
    const fetch = (async () => json(200, { ok: true, valid_minutes: 5 })) as typeof globalThis.fetch;
    const api = createApi({ baseUrl: BASE, session, fetch });
    await expect(staffStepUp(api, 'pw')).rejects.toEqual(new ApiError(200, 'bad_response'));
  });
});

describe('step-up scope', () => {
  it('is not sent after another account signs in, nor to /v1/auth/*', async () => {
    const seen: { path: string; stepUp: string | null }[] = [];
    const session = new Session(memoryKeyStore(), 'console');
    await session.save({ access_token: 'a0', refresh_token: 'r0', role: 'staff_admin', subject: 'u1' });
    const fetch = (async (input: RequestInfo | URL) => {
      const req = input as Request;
      seen.push({ path: new URL(req.url).pathname, stepUp: req.headers.get('X-Step-Up') });
      return json(200, {});
    }) as typeof globalThis.fetch;
    const api = createApi({ baseUrl: BASE, session, fetch });
    api.setStepUp('su1', 5);
    await unwrap(api.client.GET('/v1/admin/me/account'));
    await api.request('/v1/auth/sessions');
    await session.save({ access_token: 'b0', refresh_token: 'q0', role: 'staff_admin', subject: 'u2' });
    await unwrap(api.client.GET('/v1/admin/me/account'));
    expect(seen).toEqual([
      { path: '/v1/admin/me/account', stepUp: 'su1' },
      { path: '/v1/auth/sessions', stepUp: null },
      { path: '/v1/admin/me/account', stepUp: null },
    ]);
  });
});

describe('timeout', () => {
  it('covers a body that never finishes, not only the headers', async () => {
    const session = new Session(memoryKeyStore(), 'customer');
    const fetch = (async (input: RequestInfo | URL) => {
      const signal = (input as Request).signal;
      const body = new ReadableStream({
        start(c) {
          c.enqueue(new TextEncoder().encode('{"ok":'));
          signal.addEventListener('abort', () => c.error(new Error('aborted')));
        },
      });
      return new Response(body, { status: 200, headers: { 'Content-Type': 'application/json' } });
    }) as typeof globalThis.fetch;
    const api = createApi({ baseUrl: BASE, session, fetch, timeoutMs: 20 });
    await expect(unwrap(api.client.GET('/v1/services'))).rejects.toEqual(new ApiError(0, 'timeout'));
  });
});

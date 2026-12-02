import { describe, expect, it } from '@jest/globals';

import { logout, staffLogin, staffLoginTotpEnrol, staffLoginVerify, staffStepUp } from '../src/auth';
import { createApi, localLock } from '../src/client';
import { ApiError } from '../src/errors';
import { b64urlToBytes, bytesToB64url, parseChallenge } from '../src/mfa';
import { COOKIE_REFRESH, memoryKeyStore, parseTokens, Session } from '../src/session';

const BASE = 'https://work.test';
const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
const staffTokens = { access_token: 'a1', refresh_token: 'r1', role: 'staff_admin', subject: 's1' };
const cookieTokens = { access_token: 'a1', role: 'staff_admin', subject: 's1' };

interface Call {
  path: string;
  headers: Headers;
  body: unknown;
}

function fake(handler: (path: string, body: unknown) => Response) {
  const calls: Call[] = [];
  const fn = async (input: RequestInfo | URL, init?: RequestInit) => {
    const req = input instanceof Request ? input : new Request(input, init);
    const text = await req.clone().text();
    const body: unknown = text ? JSON.parse(text) : undefined;
    const path = new URL(req.url).pathname;
    calls.push({ path, headers: req.headers, body });
    return handler(path, body);
  };
  return { fn: fn as typeof fetch, calls };
}

describe('refresh token transport', () => {
  it('a cookie answer stores the marker; a body answer is still required without the cookie', () => {
    expect(parseTokens(cookieTokens, 200, true).refresh_token).toBe(COOKIE_REFRESH);
    expect(parseTokens(staffTokens, 200, true).refresh_token).toBe('r1');
    expect(() => parseTokens(cookieTokens, 200)).toThrow(new ApiError(200, 'bad_response'));
  });

  it('refreshes with the cookie only: the header, no body, and the marker stays', async () => {
    const store = memoryKeyStore({
      'console.refresh': COOKIE_REFRESH,
      'console.role': 'staff_admin',
      'console.subject': 's1',
    });
    const session = new Session(store, 'console');
    await session.restore();
    const f = fake((path) =>
      path === '/v1/auth/refresh' ? json(200, { ...cookieTokens, access_token: 'a2' }) : json(200, {}),
    );
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn, lock: localLock, refreshCookie: true });
    await expect(api.refresh()).resolves.toBe(true);
    expect(f.calls[0]?.headers.get('X-Refresh-Transport')).toBe('cookie');
    expect(f.calls[0]?.body).toBeUndefined();
    expect(session.accessToken).toBe('a2');
    expect(store.data.get('console.refresh')).toBe(COOKIE_REFRESH);
  });

  it('moves a stored body token into the cookie on its next refresh', async () => {
    const store = memoryKeyStore({ 'console.refresh': 'r0', 'console.role': 'staff_admin', 'console.subject': 's1' });
    const session = new Session(store, 'console');
    await session.restore();
    const f = fake(() => json(200, cookieTokens));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn, lock: localLock, refreshCookie: true });
    await expect(api.refresh()).resolves.toBe(true);
    expect(f.calls[0]?.body).toEqual({ refresh_token: 'r0' });
    expect(f.calls[0]?.headers.get('X-Refresh-Transport')).toBe('cookie');
    expect(store.data.get('console.refresh')).toBe(COOKIE_REFRESH);
  });

  it('native apps send no transport header', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fake(() => json(200, staffTokens));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await staffLogin(api, 'a@b.kr', 'pw');
    expect(f.calls[0]?.headers.get('X-Refresh-Transport')).toBeNull();
  });

  it('signs out with the cookie: header, no body', async () => {
    const store = memoryKeyStore({
      'console.refresh': COOKIE_REFRESH,
      'console.role': 'staff_admin',
      'console.subject': 's1',
    });
    const session = new Session(store, 'console');
    await session.restore();
    const f = fake(() => json(200, { ok: true }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn, lock: localLock, refreshCookie: true });
    await logout(api);
    expect(f.calls[0]).toMatchObject({ path: '/v1/auth/logout', body: undefined });
    expect(f.calls[0]?.headers.get('X-Refresh-Transport')).toBe('cookie');
    expect(store.data.size).toBe(0);
  });
});

describe('staff second step', () => {
  it('a full challenge is returned, not stored', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fake(() =>
      json(200, { mfa_required: true, mfa_token: 'm1', methods: ['totp', 'recovery'], enrol: false }),
    );
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(staffLogin(api, 'a@b.kr', 'pw')).resolves.toEqual({
      mfaToken: 'm1',
      methods: ['totp', 'recovery'],
      enrol: false,
    });
    expect(session.snapshot().signedIn).toBe(false);
    expect(parseChallenge({ mfa_required: true, mfa_token: 'm1' })).toBeNull();
  });

  it('a temporary password asks for a new one first, with no session', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fake(() => json(200, { password_change_required: true, change_token: 'ct1' }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(staffLogin(api, 'a@b.kr', 'temp')).resolves.toEqual({ changeToken: 'ct1', breached: false });
    expect(session.snapshot().signedIn).toBe(false);
  });

  it('a breached password asks for a new one after the factor, with no session', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fake(() => json(200, { password_change_required: true, change_token: 'ct2', reason: 'breached' }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn, refreshCookie: true });
    await expect(staffLoginVerify(api, 'm1', { code: '123456' })).resolves.toEqual({
      changeToken: 'ct2',
      breached: true,
    });
    expect(session.snapshot().signedIn).toBe(false);
  });

  it('the code finishes the sign-in', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fake(() => json(200, cookieTokens));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn, refreshCookie: true });
    await expect(staffLoginVerify(api, 'm1', { code: '123456' })).resolves.toBeNull();
    expect(f.calls[0]).toMatchObject({
      path: '/v1/auth/staff/login/verify',
      body: { mfa_token: 'm1', code: '123456' },
    });
    expect(session.snapshot()).toEqual({ signedIn: true, role: 'staff_admin', subject: 's1' });
  });

  it('a recovery code signs in with a step-up for the next factor change', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fake(() => json(200, { ...cookieTokens, stepup_token: 'rs', valid_minutes: 5, recovered: true }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn, refreshCookie: true });
    await staffLoginVerify(api, 'm1', { recovery_code: 'AAAA-BBBB' });
    expect(session.snapshot().signedIn).toBe(true);
    await api.request('/v1/admin/me/mfa/totp/setup', { method: 'POST' });
    expect(f.calls[1]?.headers.get('X-Step-Up')).toBe('rs');
  });

  it('a mandatory set-up keeps the session back until the recovery codes were shown', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fake(() => json(200, { ...staffTokens, recovery_codes: ['AAAA-BBBB-CCCC-DDDD'] }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    const done = await staffLoginTotpEnrol(api, 'm1', '123456');
    expect(done.codes).toEqual(['AAAA-BBBB-CCCC-DDDD']);
    expect(session.snapshot().signedIn).toBe(false);
    await done.finish();
    expect(session.snapshot().signedIn).toBe(true);
  });

  it('a wrong factor is an error with its status', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const api = createApi({
      baseUrl: BASE,
      session,
      fetch: fake(() => json(401, { error: { code: 'unauthorized' } })).fn,
    });
    await expect(staffLoginVerify(api, 'm1', { code: '000000' })).rejects.toMatchObject({ status: 401 });
    expect(session.snapshot().signedIn).toBe(false);
  });

  it('step-up sends the code instead of the password once the account has a factor', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    await session.save(staffTokens);
    const f = fake(() => json(200, { stepup_token: 'st', valid_minutes: 5 }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await staffStepUp(api, { code: '123456' });
    expect(f.calls[0]).toMatchObject({ path: '/v1/auth/staff/step-up', body: { code: '123456' } });
    await staffStepUp(api, 'pw');
    expect(f.calls[1]?.body).toEqual({ password: 'pw' });
  });
});

describe('base64url', () => {
  it('round-trips WebAuthn bytes without padding', () => {
    const bytes = new Uint8Array([0, 1, 250, 251, 252, 253, 254, 255]);
    const text = bytesToB64url(bytes);
    expect(text).not.toMatch(/[+/=]/);
    expect(Array.from(b64urlToBytes(text))).toEqual(Array.from(bytes));
    expect(bytesToB64url(bytes.buffer)).toBe(text);
  });
});

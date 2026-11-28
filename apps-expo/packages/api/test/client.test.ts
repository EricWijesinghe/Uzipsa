import { describe, expect, it, jest } from '@jest/globals';
import { createApi, tokenExpired, unwrap } from '../src/client';
import { ApiError } from '../src/errors';
import { memoryKeyStore, Session } from '../src/session';
import { consentPayload, logout, requestOtp, staffLogin, staffStepUp, verifyOtp, withStepUp } from '../src/auth';

const BASE = 'https://api.test';
const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
const tokens = (n: number) => ({ access_token: `a${n}`, refresh_token: `r${n}`, role: 'customer', subject: 's1' });

/** A fake server: records each call and answers from `handler`. */
function fakeFetch(handler: (path: string, req: Request, body: unknown) => Response | Promise<Response>) {
  const calls: { path: string; auth: string | null; body: unknown }[] = [];
  const fn = async (input: RequestInfo | URL, init?: RequestInit) => {
    const req = input instanceof Request ? input : new Request(input, init);
    const text = await req.clone().text();
    const body = text ? JSON.parse(text) : undefined;
    const path = new URL(req.url).pathname;
    calls.push({ path, auth: req.headers.get('Authorization'), body });
    return handler(path, req, body);
  };
  return { fn: fn as typeof fetch, calls };
}

async function signedInSession(access = 'a0') {
  const store = memoryKeyStore({ 'customer.refresh': 'r0', 'customer.role': 'customer', 'customer.subject': 's1' });
  const session = new Session(store, 'customer');
  await session.restore();
  if (access) await session.save({ ...tokens(0), access_token: access });
  return { session, store };
}

describe('createApi', () => {
  it('sends the bearer token and returns the body', async () => {
    const { session } = await signedInSession();
    const f = fakeFetch(() => json(200, { name: 'kim' }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(unwrap(api.client.GET('/v1/me'))).resolves.toEqual({ name: 'kim' });
    expect(f.calls[0]).toMatchObject({ path: '/v1/me', auth: 'Bearer a0' });
  });

  it('refreshes once for concurrent 401s and retries each request once with the new token', async () => {
    const { session, store } = await signedInSession('stale');
    let refreshes = 0;
    const f = fakeFetch(async (path, req) => {
      if (path === '/v1/auth/refresh') {
        refreshes += 1;
        await new Promise((r) => setTimeout(r, 5));
        return json(200, tokens(1));
      }
      return req.headers.get('Authorization') === 'Bearer a1' ? json(200, { ok: path }) : json(401, {});
    });
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    const results = await Promise.all([
      unwrap(api.client.GET('/v1/me')),
      unwrap(api.client.GET('/v1/me/coupons')),
      unwrap(api.client.POST('/v1/me/addresses', { body: { label: 'home' } })),
    ]);
    expect(results).toEqual([{ ok: '/v1/me' }, { ok: '/v1/me/coupons' }, { ok: '/v1/me/addresses' }]);
    expect(refreshes).toBe(1);
    expect(store.data.get('customer.refresh')).toBe('r1');
    // the retried POST still carries its body
    expect(f.calls.filter((c) => c.path === '/v1/me/addresses').map((c) => c.body)).toEqual([
      { label: 'home' },
      { label: 'home' },
    ]);
  });

  it('signs out when the refresh is refused', async () => {
    const { session, store } = await signedInSession('stale');
    const f = fakeFetch((path) =>
      path === '/v1/auth/refresh' ? json(401, { error: { code: 'unauthorized' } }) : json(401, {}),
    );
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(unwrap(api.client.GET('/v1/me'))).rejects.toMatchObject({ status: 401 });
    expect(session.snapshot().signedIn).toBe(false);
    expect(store.data.size).toBe(0);
  });

  it('keeps the session when the refresh cannot reach the server', async () => {
    const { session } = await signedInSession('stale');
    const f = fakeFetch((path) => {
      if (path === '/v1/auth/refresh') throw new TypeError('offline');
      return json(401, {});
    });
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(unwrap(api.client.GET('/v1/me'))).rejects.toEqual(new ApiError(0, 'network'));
    expect(session.snapshot().signedIn).toBe(true);
  });

  it('does not refresh on a 401 from sign-in paths', async () => {
    const { session } = await signedInSession();
    const f = fakeFetch(() => json(401, { error: { code: 'otp_invalid' } }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(
      verifyOtp(api, { phone: '01012345678', code: '000000', consents: consentPayload({}) }),
    ).rejects.toEqual(new ApiError(401, 'otp_invalid'));
    expect(f.calls.map((c) => c.path)).toEqual(['/v1/auth/verify']);
  });

  it('refreshes first when only a stored refresh token exists (cold start)', async () => {
    const { session } = await signedInSession('');
    const f = fakeFetch((path, req) =>
      path === '/v1/auth/refresh' ? json(200, tokens(2)) : json(200, { auth: req.headers.get('Authorization') }),
    );
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(unwrap(api.client.GET('/v1/me'))).resolves.toEqual({ auth: 'Bearer a2' });
    expect(f.calls.map((c) => c.path)).toEqual(['/v1/auth/refresh', '/v1/me']);
  });

  it('maps a slow answer to a timeout', async () => {
    const { session } = await signedInSession();
    const slow = ((_: RequestInfo | URL, init?: RequestInit) =>
      new Promise((_resolve, reject) => {
        const signal = init?.signal ?? (_ as Request).signal;
        signal?.addEventListener('abort', () => reject(new Error('aborted')));
      })) as typeof fetch;
    const api = createApi({ baseUrl: BASE, session, fetch: slow, timeoutMs: 10 });
    await expect(unwrap(api.client.GET('/v1/me'))).rejects.toEqual(new ApiError(0, 'timeout'));
  });
});

describe('auth calls', () => {
  it('signs a customer in with the phone code and stores the tokens', async () => {
    const store = memoryKeyStore();
    const session = new Session(store, 'customer');
    const f = fakeFetch((path) =>
      path === '/v1/auth/otp' ? json(200, { dev_code: '123456' }) : json(200, { ...tokens(1), is_new: true }),
    );
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await expect(requestOtp(api, '01012345678', 'ko')).resolves.toBe('123456');
    const consents = consentPayload({ terms: true, privacy: true });
    await expect(verifyOtp(api, { phone: '01012345678', code: '123456', consents })).resolves.toBe(true);
    expect(f.calls[1]?.body).toMatchObject({ audience: 'customer', code: '123456', consents });
    expect(session.snapshot()).toEqual({ signedIn: true, role: 'customer', subject: 's1' });
    expect(store.data.get('customer.refresh')).toBe('r1');
  });

  it('signs staff in with the password alone', async () => {
    const session = new Session(memoryKeyStore(), 'console');
    const f = fakeFetch(() => json(200, { ...tokens(1), role: 'staff_admin' }));
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await staffLogin(api, 'a@b.kr', 'pw');
    expect(f.calls[0]).toMatchObject({ path: '/v1/auth/staff/login', body: { email: 'a@b.kr', password: 'pw' } });
    expect(session.snapshot()).toEqual({ signedIn: true, role: 'staff_admin', subject: 's1' });
  });
  it('logs out locally even when the server is unreachable', async () => {
    const { session } = await signedInSession();
    const f = fakeFetch(() => {
      throw new TypeError('offline');
    });
    const api = createApi({ baseUrl: BASE, session, fetch: f.fn });
    await logout(api);
    expect(session.snapshot().signedIn).toBe(false);
    expect(f.calls[0]?.body).toEqual({ refresh_token: 'r0' });
  });
});

describe('password step-up', () => {
  async function staffApi(handler: (path: string, req: Request, body: unknown) => Response) {
    const session = new Session(memoryKeyStore(), 'console');
    await session.save({ ...tokens(0), role: 'staff_admin' });
    const f = fakeFetch(handler);
    return { api: createApi({ baseUrl: BASE, session, fetch: f.fn }), calls: f.calls, session };
  }

  it('asks for the password on stepup_required, then sends X-Step-Up on the retry', async () => {
    const seen: (string | null)[] = [];
    const { api, calls } = await staffApi((path, req) => {
      if (path === '/v1/auth/staff/step-up') return json(200, { stepup_token: 'su1', valid_minutes: 5 });
      seen.push(req.headers.get('X-Step-Up'));
      return req.headers.get('X-Step-Up') === 'su1'
        ? json(200, { refunded: true })
        : json(403, { error: { code: 'stepup_required' } });
    });
    let asked = 0;
    const result = await withStepUp(
      () => unwrap(api.client.GET('/v1/admin/me/account')),
      async () => {
        asked += 1;
        await staffStepUp(api, 'secret');
        return true;
      },
    );
    expect(result).toEqual({ refunded: true });
    expect(asked).toBe(1);
    expect(seen).toEqual([null, 'su1']);
    expect(calls[1]).toMatchObject({ path: '/v1/auth/staff/step-up', body: { password: 'secret' }, auth: 'Bearer a0' });
  });

  it('rethrows when the password prompt is cancelled and never asks for other errors', async () => {
    const { api } = await staffApi(() => json(403, { error: { code: 'stepup_required' } }));
    await expect(
      withStepUp(
        () => unwrap(api.client.GET('/v1/admin/me/account')),
        async () => false,
      ),
    ).rejects.toEqual(new ApiError(403, 'stepup_required'));
    const ask = jest.fn(async () => true);
    const { api: api2 } = await staffApi(() => json(403, { error: { code: 'forbidden' } }));
    await expect(withStepUp(() => unwrap(api2.client.GET('/v1/admin/me/account')), ask)).rejects.toEqual(
      new ApiError(403, 'forbidden'),
    );
    expect(ask).not.toHaveBeenCalled();
  });

  it('sends a wrong password once (no refresh retry), maps it to 401 and keeps no token', async () => {
    const seen: (string | null)[] = [];
    const { api, calls } = await staffApi((path, req) => {
      if (path === '/v1/auth/staff/step-up') return json(401, { error: { code: 'unauthorized' } });
      seen.push(req.headers.get('X-Step-Up'));
      return json(200, {});
    });
    await expect(staffStepUp(api, 'wrong')).rejects.toMatchObject({ status: 401 });
    expect(calls.map((c) => c.path)).toEqual(['/v1/auth/staff/step-up']);
    await unwrap(api.client.GET('/v1/me'));
    expect(seen).toEqual([null]);
  });

  it('refreshes an expired access token before the password check', async () => {
    const jwt = (exp: number) => `h.${btoa(JSON.stringify({ exp })).replace(/=+$/, '')}.s`;
    const { api, calls, session } = await staffApi((path) =>
      path === '/v1/auth/refresh'
        ? json(200, { ...tokens(1), role: 'staff_admin' })
        : json(200, { stepup_token: 'su1', valid_minutes: 5 }),
    );
    await session.save({ ...tokens(0), role: 'staff_admin', access_token: jwt(Date.now() / 1000 - 60) });
    await staffStepUp(api, 'pw');
    expect(calls.map((c) => c.path)).toEqual(['/v1/auth/refresh', '/v1/auth/staff/step-up']);
    expect(calls[1]?.auth).toBe('Bearer a1');
  });

  it('drops the token after it expires and on sign-out', async () => {
    const seen: (string | null)[] = [];
    const { api } = await staffApi((path, req) => {
      if (path === '/v1/auth/staff/step-up') return json(200, { stepup_token: 'su1', valid_minutes: 5 });
      if (path === '/v1/me') seen.push(req.headers.get('X-Step-Up'));
      return json(200, {});
    });
    const now = jest.spyOn(Date, 'now');
    now.mockReturnValue(1_000_000);
    await staffStepUp(api, 'pw');
    await unwrap(api.client.GET('/v1/me'));
    now.mockReturnValue(1_000_000 + 5 * 60_000 + 1);
    await unwrap(api.client.GET('/v1/me'));
    now.mockReturnValue(1_000_000);
    await staffStepUp(api, 'pw');
    await logout(api);
    await unwrap(api.client.GET('/v1/me'));
    now.mockRestore();
    expect(seen).toEqual(['su1', null, null]);
  });
});

describe('tokenExpired', () => {
  const jwt = (payload: object) => `h.${btoa(JSON.stringify(payload))}.s`;
  it('reads exp from the JWT with some slack and leaves unreadable tokens to the server', () => {
    const now = 1_700_000_000_000;
    expect(tokenExpired(jwt({ exp: now / 1000 + 600 }), now)).toBe(false);
    expect(tokenExpired(jwt({ exp: now / 1000 + 10 }), now)).toBe(true);
    expect(tokenExpired(jwt({ exp: now / 1000 - 1 }), now)).toBe(true);
    expect(tokenExpired('opaque', now)).toBe(false);
    expect(tokenExpired('a.%%%.c', now)).toBe(false);
    expect(tokenExpired(jwt({}), now)).toBe(false);
  });
});

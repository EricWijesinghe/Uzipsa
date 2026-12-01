import { describe, expect, it, vi } from 'vitest';

import { createApi } from './api';
import { createMemoryTokenStore } from './auth/token-store';
import { createFakeServer, failure, json, success } from './testing/fake-server';
import responses from './testing/server-responses.json';

import type { Api } from './api';
import type { RefreshTokenStore } from './auth/token-store';
import type { FakeServer } from './testing/fake-server';

const LOGIN = '/v1/auth/staff/login';
const LOGOUT = '/v1/auth/logout';
const REFRESH = '/v1/auth/refresh';

interface Fixture {
  readonly server: FakeServer;
  readonly api: Api;
  readonly store: RefreshTokenStore;
  readonly advance: (ms: number) => void;
}

function setUp(): Fixture {
  const server = createFakeServer();
  server.on('POST', LOGIN, () => json(200, responses.login));
  server.on('POST', REFRESH, () => json(200, responses.tokenRefresh));
  server.on('POST', LOGOUT, () => json(200, responses.ok));
  server.on('GET', '/v1/desk/me', () => json(200, responses.me));
  let clock = 0;
  const store = createMemoryTokenStore();
  const api = createApi({
    baseUrl: server.baseUrl,
    refreshTokenStore: store,
    fetch: server.fetch,
    now: () => clock,
  });
  return {
    server,
    api,
    store,
    advance: (ms) => {
      clock += ms;
    },
  };
}

async function signedIn(): Promise<Fixture> {
  const fixture = setUp();
  await fixture.api.auth.login({ loginId: 'agent02', password: 'password1' });
  return fixture;
}

describe('로그인 · 로그아웃', () => {
  it('로그인하면 내 정보를 돌려주고, 그 뒤 요청에 토큰이 실린다', async () => {
    const { server, api, store } = setUp();

    const me = await api.auth.login({ loginId: ' agent02 ', password: 'password1' });

    expect(me).toMatchObject({ loginId: 'agent02', role: 'AGENT' });
    expect(api.session.isSignedIn()).toBe(true);
    await expect(store.load()).resolves.toBe('refresh-token-value');
    expect(server.requests[0]).toMatchObject({
      path: LOGIN,
      authorization: null,
      body: { email: 'agent02', password: 'password1' },
    });
    expect(server.requests[1]).toMatchObject({
      path: '/v1/desk/me',
      authorization: 'Bearer access.jwt.value',
    });
  });

  it('비밀번호가 틀리면(서버 401) 세션이 열리지 않고 아이디 · 비밀번호 오류로 알린다', async () => {
    const { server, api, store } = setUp();
    server.on('POST', LOGIN, () => failure(401, 'UNAUTHORIZED'));

    await expect(
      api.auth.login({ loginId: 'agent05', password: 'password1' }),
    ).rejects.toMatchObject({ code: 'INVALID_CREDENTIALS' });

    expect(api.session.isSignedIn()).toBe(false);
    await expect(store.load()).resolves.toBeNull();
  });

  it('2단계 인증 계정은 코드를 물은 뒤, 같은 이메일과 코드로 로그인을 마친다', async () => {
    const { server, api } = setUp();
    server.on('POST', LOGIN, () =>
      success({ mfaRequired: true, mfaToken: 'mfa-1', methods: ['totp'], enrol: false }),
    );
    server.on('POST', '/v1/auth/staff/login/verify', () => json(200, responses.login));

    await expect(
      api.auth.login({ loginId: 'agent02', password: 'password1' }),
    ).rejects.toMatchObject({ code: 'MFA_CODE_REQUIRED' });
    expect(api.session.isSignedIn()).toBe(false);

    const me = await api.auth.login({ loginId: 'agent02', password: 'password1', code: '123456' });

    expect(me).toMatchObject({ name: '김상담' });
    expect(
      server.requests.find((r) => r.path === '/v1/auth/staff/login/verify')?.body,
    ).toStrictEqual({
      mfaToken: 'mfa-1',
      code: '123456',
    });
  });

  it('틀린 코드는 INVALID_CODE, 인증 수단이 없거나 패스키뿐이면 콘솔에서 설정하라고 알린다', async () => {
    const { server, api } = setUp();
    server.on('POST', LOGIN, () =>
      success({ mfaRequired: true, mfaToken: 'mfa-1', methods: ['totp'], enrol: false }),
    );
    server.on('POST', '/v1/auth/staff/login/verify', () => failure(401, 'UNAUTHORIZED'));
    await expect(api.auth.login({ loginId: 'a', password: 'p' })).rejects.toMatchObject({
      code: 'MFA_CODE_REQUIRED',
    });
    await expect(
      api.auth.login({ loginId: 'a', password: 'p', code: '000000' }),
    ).rejects.toMatchObject({
      code: 'INVALID_CODE',
    });

    server.on('POST', LOGIN, () =>
      success({ mfaRequired: true, mfaToken: 'mfa-2', methods: [], enrol: true }),
    );
    await expect(api.auth.login({ loginId: 'b', password: 'p' })).rejects.toMatchObject({
      code: 'MFA_ENROL_REQUIRED',
    });

    server.on('POST', LOGIN, () =>
      success({ mfaRequired: true, mfaToken: 'mfa-3', methods: ['passkey'], enrol: false }),
    );
    await expect(api.auth.login({ loginId: 'c', password: 'p' })).rejects.toMatchObject({
      code: 'MFA_TOTP_REQUIRED',
    });
  });

  it('로그아웃은 지금 갱신 토큰을 서버에 보내 끊고, 이 PC 의 세션을 지운다', async () => {
    const { server, api, store } = await signedIn();
    const onSignedOut = vi.fn<(reason: string) => void>();
    api.session.onSignedOut(onSignedOut);

    await api.auth.logout();

    expect(server.requests.at(-1)).toMatchObject({
      path: LOGOUT,
      authorization: 'Bearer access.jwt.value',
      body: { refreshToken: 'refresh-token-value' },
    });
    expect(api.session.isSignedIn()).toBe(false);
    await expect(store.load()).resolves.toBeNull();
    expect(onSignedOut).toHaveBeenCalledExactlyOnceWith('logout');
  });

  it('접근 토큰이 만료된 뒤의 로그아웃은 갱신으로 바뀐 새 갱신 토큰을 보낸다', async () => {
    const { server, api, advance } = await signedIn();
    advance(1800 * 1000);

    await api.auth.logout();

    expect(server.requests.at(-1)).toMatchObject({
      path: LOGOUT,
      authorization: 'Bearer access.jwt.next',
      body: { refreshToken: 'refresh-token-next' },
    });
  });

  it('서버에 닿지 못해도 이 PC 에서는 로그아웃된다', async () => {
    const { server, api, store } = await signedIn();
    server.on('POST', LOGOUT, () => failure(500, 'INTERNAL_SERVER_ERROR'));

    await expect(api.auth.logout()).resolves.toBeUndefined();

    expect(api.session.isSignedIn()).toBe(false);
    await expect(store.load()).resolves.toBeNull();
  });
});

describe('통화 · 견적 요청', () => {
  it('통화내역은 고른 조건만 쿼리로 보내고 쪽 단위 결과를 돌려준다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/calls', () => json(200, responses.calls));

    const page = await api.calls.list({
      from: '2026-11-10',
      to: '2026-11-10',
      mine: true,
      status: 'MISSED',
      q: '',
      brandId: undefined,
      page: 0,
    });

    expect(server.requests.at(-1)?.query.toString()).toBe(
      'from=2026-11-10&to=2026-11-10&mine=true&status=MISSED&page=0',
    );
    expect(page.totalElements).toBe(2);
    expect(page.content[0]?.startedAt).toBeInstanceOf(Date);
    expect(page.content[1]).toMatchObject({ callerNumber: null, memo: null });
  });

  it('조건 없이도 부를 수 있다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/calls/by-caller', () => json(200, responses.callsByCaller));

    const page = await api.calls.listByCaller();

    expect(server.requests.at(-1)?.query.toString()).toBe('');
    expect(page.content.map((group) => group.callerNumber)).toStrictEqual(['01012345678', null]);
  });

  it('메모를 쓰면 마지막으로 고친 사람과 시각이 온다. 지우면 null 이다', async () => {
    const { server, api } = await signedIn();
    server.on('PUT', '/v1/desk/calls/101/memo', () => json(200, responses.memo));

    const written = await api.calls.writeMemo(101, '32평 견적 안내');

    expect(server.requests.at(-1)?.body).toStrictEqual({ content: '32평 견적 안내' });
    expect(written).toMatchObject({ content: '32평 견적 안내', updatedByName: '김상담' });

    server.on('PUT', '/v1/desk/calls/101/memo', () => json(200, responses.successNull));

    await expect(api.calls.writeMemo(101, '')).resolves.toBeNull();
  });

  it('견적은 조건을 쿼리로 보낸다. 유입 경로를 비우면 빼고 보낸다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/quote', () => json(200, responses.quoteUnavailable));

    const quote = await api.catalog.quote({
      brandId: 1,
      regionId: 'gwangju',
      pyeong: 32,
      condition: 'OCCUPIED',
      housingType: 'VILLA',
    });

    expect(server.requests.at(-1)?.query.toString()).toBe(
      'brandId=1&regionId=gwangju&pyeong=32&condition=OCCUPIED&housingType=VILLA',
    );
    expect(quote).toMatchObject({ quote: null, unavailableCode: 'PRICE_POLICY_NOT_FOUND' });
  });

  it('내 키폰이 받았다고 알리면 맞춘 통화 번호가 온다. 고객 번호를 모르면 빼고 보낸다', async () => {
    const { server, api } = await signedIn();
    server.on('POST', '/v1/desk/signals/answered', () => json(200, responses.phoneSignal));

    const matched = await api.phoneSignals.answered({ phoneId: 11, callerNumber: '01012345678' });

    expect(server.requests.at(-1)?.body).toStrictEqual({
      phoneId: 11,
      callerNumber: '01012345678',
    });
    expect(matched).toStrictEqual({ callId: 101 });

    await api.phoneSignals.answered({ phoneId: 11 });

    expect(server.requests.at(-1)?.body).toStrictEqual({ phoneId: 11 });
  });

  it('통화가 끝났다고 알린다. 맞는 통화가 없어도 오류가 아니고 통화 번호가 비어 온다', async () => {
    const { server, api } = await signedIn();
    server.on('POST', '/v1/desk/signals/ended', () => json(200, responses.phoneSignalNoMatch));

    const result = await api.phoneSignals.ended(11);

    expect(server.requests.at(-1)?.body).toStrictEqual({ phoneId: 11 });
    expect(result).toStrictEqual({ callId: null });
  });

  it('내게 배정되지 않은 키폰으로 알리면 그 까닭이 코드로 온다', async () => {
    const { server, api } = await signedIn();
    server.on('POST', '/v1/desk/signals/answered', () => failure(403, 'PHONE_NOT_MINE'));

    await expect(api.phoneSignals.answered({ phoneId: 12 })).rejects.toMatchObject({
      code: 'PHONE_NOT_MINE',
    });
  });

  it('조회는 부른 쪽이 그만둘 수 있다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/calls/live', () => success(responses.live.data));
    const controller = new AbortController();
    controller.abort();

    await api.calls.live({ signal: controller.signal }).catch(() => undefined);

    expect(server.requests.at(-1)?.signal?.aborted).toBe(true);
  });
});

describe('상담사가 고르는 목록', () => {
  it('받은 사람으로 고를 수 있는 사람들을 받는다. 그만둔 사람도 사용 중이 아니라는 표시와 함께 온다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/users', () => json(200, responses.users));

    await expect(api.catalog.users()).resolves.toStrictEqual([
      { id: '00000000-0000-7000-8000-000000000002', name: '김상담', active: true },
      { id: '00000000-0000-7000-8000-000000000003', name: '박상담', active: true },
      { id: '00000000-0000-7000-8000-000000000004', name: '이상담', active: false },
    ]);
  });

  it('켜진 유입 경로를 받는다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/inflow-sources', () => json(200, responses.inflowSources));

    await expect(api.catalog.inflowSources()).resolves.toStrictEqual([
      { id: 5, name: '네이버' },
      { id: 6, name: '당근' },
    ]);
  });

  it('메모의 빠른 태그를 관리자가 정한 순서대로 받는다', async () => {
    const { server, api } = await signedIn();
    server.on('GET', '/v1/desk/quick-tags', () => json(200, responses.quickTags));

    await expect(api.catalog.quickTags()).resolves.toStrictEqual([
      { id: 1, name: '견적만 문의' },
      { id: 2, name: '예약 확정' },
    ]);
  });
});

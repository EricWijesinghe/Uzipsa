import { describe, expect, it, vi } from 'vitest';

import { ApiError } from '../http/api-error';
import { createTransport } from '../http/transport';
import { createFakeServer, failure, success } from '../testing/fake-server';

import { createSession } from './session';
import { createMemoryTokenStore } from './token-store';

import type { FakeServer } from '../testing/fake-server';
import type { SessionControl } from './session';
import type { RefreshTokenStore } from './token-store';

const REFRESH = '/v1/auth/refresh';
// 토큰에서 exp 를 못 읽을 때의 수명(ACCESS_TTL_FALLBACK_MS). 견본 토큰은 JWT 가 아니다.
const HALF_HOUR = 15 * 60;

interface Fixture {
  readonly server: FakeServer;
  readonly session: SessionControl;
  readonly store: RefreshTokenStore;
  readonly advance: (ms: number) => void;
}

// 서버는 갱신할 때마다 토큰 번호를 하나씩 올려 준다: access-2 · refresh-2, access-3 · refresh-3 …
function setUp(stored: string | null = null): Fixture {
  const server = createFakeServer();
  let issued = 1;
  server.on('POST', REFRESH, () => {
    issued += 1;
    return success({
      accessToken: `access-${issued}`,
      refreshToken: `refresh-${issued}`,
      role: 'staff_consultant',
      subject: 'staff-1',
    });
  });
  let clock = 1_000_000;
  const store = createMemoryTokenStore(stored);
  const session = createSession({
    transport: createTransport({ baseUrl: 'http://server.test', fetch: server.fetch }),
    store,
    now: () => clock,
  });
  return {
    server,
    session,
    store,
    advance: (ms) => {
      clock += ms;
    },
  };
}

async function signIn(session: SessionControl): Promise<void> {
  await session.accept({
    accessToken: 'access-1',
    refreshToken: 'refresh-1',
    role: 'staff_consultant',
    subject: 'staff-1',
  });
}

describe('세션', () => {
  it('로그인하면 갱신 토큰을 보관소에 두고, 접근 토큰은 서버에 묻지 않고 준다', async () => {
    const { server, session, store } = setUp();

    await signIn(session);

    expect(session.isSignedIn()).toBe(true);
    await expect(store.load()).resolves.toBe('refresh-1');
    await expect(session.getAccessToken()).resolves.toBe('access-1');
    expect(server.requests).toHaveLength(0);
  });

  it('만료 1분 전부터는 먼저 갱신하고 새 토큰을 준다. 갱신 토큰도 새것으로 바꿔 둔다', async () => {
    const { server, session, store, advance } = setUp();
    await signIn(session);

    advance((HALF_HOUR - 61) * 1000);
    await expect(session.getAccessToken()).resolves.toBe('access-1');

    advance(2_000);
    await expect(session.getAccessToken()).resolves.toBe('access-2');

    expect(server.requests[0]?.body).toStrictEqual({ refreshToken: 'refresh-1' });
    expect(server.requests[0]?.authorization).toBeNull();
    await expect(store.load()).resolves.toBe('refresh-2');
    expect(session.refreshToken()).toBe('refresh-2');
  });

  it('요청이 몰려도 갱신은 한 번만 보낸다', async () => {
    const { server, session, advance } = setUp();
    await signIn(session);
    advance(HALF_HOUR * 1000);

    const tokens = await Promise.all(
      Array.from({ length: 10 }, async () => session.getAccessToken()),
    );

    expect(new Set(tokens)).toStrictEqual(new Set(['access-2']));
    expect(server.count('POST', REFRESH)).toBe(1);
  });

  it('갱신이 끝난 뒤의 다음 만료에는 새 갱신 토큰으로 다시 갱신한다', async () => {
    const { server, session, advance } = setUp();
    await signIn(session);

    advance(HALF_HOUR * 1000);
    await session.getAccessToken();
    advance(HALF_HOUR * 1000);
    await expect(session.getAccessToken()).resolves.toBe('access-3');

    expect(server.requests.map((request) => request.body)).toStrictEqual([
      { refreshToken: 'refresh-1' },
      { refreshToken: 'refresh-2' },
    ]);
  });

  it('서버가 갱신 토큰을 거절하면 로그아웃된다: 보관소를 비우고 알린다', async () => {
    const { server, session, store, advance } = setUp();
    await signIn(session);
    server.on('POST', REFRESH, () => failure(401, 'REFRESH_TOKEN_INVALID'));
    const onSignedOut = vi.fn<(reason: string) => void>();
    session.onSignedOut(onSignedOut);
    advance(HALF_HOUR * 1000);

    await expect(session.getAccessToken()).rejects.toMatchObject({ code: 'REFRESH_TOKEN_INVALID' });

    expect(session.isSignedIn()).toBe(false);
    await expect(store.load()).resolves.toBeNull();
    expect(onSignedOut).toHaveBeenCalledExactlyOnceWith('expired');
    await expect(session.getAccessToken()).rejects.toMatchObject({ kind: 'signed-out' });
    expect(server.count('POST', REFRESH)).toBe(1);
  });

  it('연결 실패 · 서버 장애로 갱신하지 못한 것은 로그아웃이 아니다. 다음에 다시 시도한다', async () => {
    const { server, session, store, advance } = setUp();
    await signIn(session);
    server.on('POST', REFRESH, () => failure(500, 'INTERNAL_SERVER_ERROR'));
    advance(HALF_HOUR * 1000);

    await expect(session.getAccessToken()).rejects.toBeInstanceOf(ApiError);

    expect(session.isSignedIn()).toBe(true);
    await expect(store.load()).resolves.toBe('refresh-1');

    server.on('POST', REFRESH, () =>
      success({
        accessToken: 'access-9',
        refreshToken: 'refresh-9',
        role: 'staff_consultant',
        subject: 'staff-1',
      }),
    );
    await expect(session.getAccessToken()).resolves.toBe('access-9');
  });

  it('갱신이 다른 요청과 겹쳐 물려도(409) 로그아웃이 아니다. 갱신 토큰은 서버에 그대로 살아 있다', async () => {
    const { server, session, store, advance } = setUp();
    await signIn(session);
    server.on('POST', REFRESH, () => failure(409, 'CONFLICT'));
    const onSignedOut = vi.fn<(reason: string) => void>();
    session.onSignedOut(onSignedOut);
    advance(HALF_HOUR * 1000);

    await expect(session.getAccessToken()).rejects.toMatchObject({ code: 'CONFLICT' });

    expect(session.isSignedIn()).toBe(true);
    await expect(store.load()).resolves.toBe('refresh-1');
    expect(onSignedOut).not.toHaveBeenCalled();
  });

  it('서버가 거절한 토큰이 지금 것과 같을 때만 새로 갱신한다', async () => {
    const { server, session } = setUp();
    await signIn(session);

    await expect(session.renewAfterRejection('access-1')).resolves.toBe('access-2');
    await expect(session.renewAfterRejection('access-1')).resolves.toBe('access-2');

    expect(server.count('POST', REFRESH)).toBe(1);
  });

  it('갱신을 기다리는 사이 로그아웃하면, 늦게 온 토큰으로 세션이 되살아나지 않는다', async () => {
    const { server, session, store, advance } = setUp();
    await signIn(session);
    let respond: (response: Response) => void = () => undefined;
    server.on(
      'POST',
      REFRESH,
      async () =>
        new Promise<Response>((resolve) => {
          respond = resolve;
        }),
    );
    advance(HALF_HOUR * 1000);

    const pending = session.getAccessToken();
    await vi.waitFor(() => {
      expect(server.count('POST', REFRESH)).toBe(1);
    });
    await session.end('logout');
    respond(
      success({
        accessToken: 'access-2',
        refreshToken: 'refresh-2',
        role: 'staff_consultant',
        subject: 'staff-1',
      }),
    );

    await expect(pending).rejects.toMatchObject({ kind: 'signed-out' });
    expect(session.isSignedIn()).toBe(false);
    await expect(store.load()).resolves.toBeNull();
  });

  it('듣기를 그만두면 로그아웃을 더 알리지 않는다', async () => {
    const { session } = setUp();
    await signIn(session);
    const onSignedOut = vi.fn<(reason: string) => void>();
    const stop = session.onSignedOut(onSignedOut);

    stop();
    await session.end('logout');
    await session.end('logout');

    expect(onSignedOut).not.toHaveBeenCalled();
    expect(session.isSignedIn()).toBe(false);
  });
});

// 보관소는 상담사 프로그램에서 파일이다. 백신이 붙잡고 있거나 디스크가 차면 쓰지도 지우지도 못한다.
describe('보관소가 실패할 때', () => {
  function failing(
    store: RefreshTokenStore,
    broken: { save: boolean; clear: boolean },
  ): RefreshTokenStore {
    return {
      load: store.load,
      save: async (token) => (broken.save ? Promise.reject(new Error('EPERM')) : store.save(token)),
      clear: async () => (broken.clear ? Promise.reject(new Error('EBUSY')) : store.clear()),
    };
  }

  function setUpWith(
    stored: string | null,
    broken: { save: boolean; clear: boolean },
  ): { server: FakeServer; session: SessionControl; inner: RefreshTokenStore } {
    const server = createFakeServer();
    server.on('POST', REFRESH, () =>
      success({
        accessToken: 'access-2',
        refreshToken: 'refresh-2',
        role: 'staff_consultant',
        subject: 'staff-1',
      }),
    );
    const inner = createMemoryTokenStore(stored);
    const session = createSession({
      transport: createTransport({ baseUrl: 'http://server.test', fetch: server.fetch }),
      store: failing(inner, broken),
    });
    return { server, session, inner };
  }

  it('저장하지 못해도 로그인은 된다. 켜 둔 동안은 메모리의 토큰으로 이어 간다', async () => {
    const { session } = setUpWith(null, { save: true, clear: false });

    await signIn(session);

    expect(session.isSignedIn()).toBe(true);
    await expect(session.getAccessToken()).resolves.toBe('access-1');
  });

  // 남겨 두면 다음에 켤 때 이미 쓴 토큰을 보내고, 서버는 그 계정의 세션을 모두 끊는다.
  it('갱신한 토큰을 저장하지 못하면 보관해 둔 옛 토큰을 지운다', async () => {
    const { session, inner } = setUpWith('refresh-1', { save: true, clear: false });

    await expect(session.restore()).resolves.toBe(true);

    await expect(session.getAccessToken()).resolves.toBe('access-2');
    await expect(inner.load()).resolves.toBeNull();
  });

  it('저장도 지우기도 못 해도 던지지 않는다', async () => {
    const { session } = setUpWith('refresh-1', { save: true, clear: true });

    await expect(session.restore()).resolves.toBe(true);
    expect(session.isSignedIn()).toBe(true);
  });

  it('보관해 둔 것을 지우지 못해도 세션이 끝난 것은 알린다', async () => {
    const { session } = setUpWith(null, { save: false, clear: true });
    await signIn(session);
    const onSignedOut = vi.fn<(reason: string) => void>();
    session.onSignedOut(onSignedOut);

    await session.end('logout');

    expect(session.isSignedIn()).toBe(false);
    expect(onSignedOut).toHaveBeenCalledWith('logout');
  });
});

describe('세션 되살리기', () => {
  it('보관해 둔 갱신 토큰이 없으면 로그인 화면으로 간다', async () => {
    const { server, session } = setUp();

    await expect(session.restore()).resolves.toBe(false);
    expect(server.requests).toHaveLength(0);
  });

  it('보관해 둔 갱신 토큰으로 새 토큰을 받아 로그인 상태가 된다', async () => {
    const { session, store } = setUp('refresh-1');

    await expect(session.restore()).resolves.toBe(true);

    await expect(session.getAccessToken()).resolves.toBe('access-2');
    await expect(store.load()).resolves.toBe('refresh-2');
  });

  it('보관해 둔 갱신 토큰이 거절되면 false 이고 보관소를 비운다', async () => {
    const { server, session, store } = setUp('refresh-old');
    server.on('POST', REFRESH, () => failure(401, 'REFRESH_TOKEN_INVALID'));

    await expect(session.restore()).resolves.toBe(false);
    await expect(store.load()).resolves.toBeNull();
  });

  it('되살린 뒤 다시 불러도, 받아 둔 접근 토큰이 살아 있으면 갱신을 또 보내지 않는다', async () => {
    const { server, session, store, advance } = setUp('refresh-1');
    await session.restore();

    await expect(session.restore()).resolves.toBe(true);

    expect(server.count('POST', REFRESH)).toBe(1);
    await expect(store.load()).resolves.toBe('refresh-2');

    advance(HALF_HOUR * 1000);

    await expect(session.restore()).resolves.toBe(true);
    expect(server.count('POST', REFRESH)).toBe(2);
  });

  it('켤 때 서버에 닿지 못하면 오류를 올리고 갱신 토큰은 남겨 둔다', async () => {
    const store = createMemoryTokenStore('refresh-1');
    const session = createSession({
      transport: createTransport({
        baseUrl: 'http://server.test',
        fetch: async () => Promise.reject(new TypeError('fetch failed')),
      }),
      store,
    });

    await expect(session.restore()).rejects.toMatchObject({ kind: 'network' });

    expect(session.isSignedIn()).toBe(true);
    await expect(store.load()).resolves.toBe('refresh-1');
  });
});

import { failure, json, serverResponses } from '@desk/api/testing';
import { render, screen } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { act } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop } from '../test-setup';

import { PROFILE_REFRESH_MS } from './auth-store';

const REFRESH = '/v1/auth/refresh';
const ME = '/v1/desk/me';
const LOGOUT = '/v1/auth/logout';
const BRANDS = '/v1/desk/brands';
const CALLS = '/v1/desk/calls';
const LIVE = '/v1/desk/calls/live';
const INFLOW_SOURCES = '/v1/desk/inflow-sources';
const QUICK_TAGS = '/v1/desk/quick-tags';
const QUOTES = '/v1/desk/quote';
const REGIONS = '/v1/desk/regions';
const BOOKINGS = '/v1/desk/booking-board';
const USERS = '/v1/desk/users';
const PHONES = '/v1/desk/phones/';
// 실시간 연결의 입장권.
const TICKET = '/v1/realtime/ticket';

describe('앱을 켤 때', () => {
  it('보관해 둔 갱신 토큰이 없으면 서버에 묻지 않고 로그인 창을 띄운다', async () => {
    const app = createTestApp({ refreshToken: null });
    render(app.element);
    await app.start();

    expect(app.auth.getState()).toStrictEqual({ status: 'signed-out', expired: false });
    expect(desktop.setWindowMode).toHaveBeenCalledExactlyOnceWith('login');
    expect(app.server.requests).toHaveLength(0);
    expect(screen.getByRole('button', { name: '로그인' })).toBeInTheDocument();
  });

  it('보관해 둔 갱신 토큰이 있으면 상담 창으로 뜨고, 새 토큰과 내 정보를 받은 뒤 화면에 보일 것을 받는다', async () => {
    const app = createTestApp();
    render(app.element);
    await app.start();

    expect(app.auth.getState()).toMatchObject({
      status: 'signed-in',
      profile: { loginId: 'agent02', name: '김상담' },
    });
    expect(desktop.setWindowMode).toHaveBeenCalledWith('main');
    expect(desktop.setWindowMode).not.toHaveBeenCalledWith('login');
    const paths = app.server.requests.map((request) => request.path);

    expect(paths.slice(0, 2)).toStrictEqual([REFRESH, ME]);
    // 로그인한 뒤에는 오늘 들어온 전화 · 실시간 목록 · 고를 목록(브랜드 · 상담사 · 지역 · 유입 경로 · 빠른 태그)을 나란히 받는다.
    // 견적은 고를 목록이 온 뒤에 받으므로 여기서는 세지 않는다. 내 키폰에 붙으면서 부르는 것도 따로 본다.
    // 열린 통화가 없으니 대기 화면이 뜨고, 거기 보일 예약 수도 받는다.
    expect(
      paths
        .slice(2)
        .filter((path) => path !== QUOTES && path !== TICKET && !path.startsWith(PHONES))
        .toSorted(),
    ).toStrictEqual(
      [BRANDS, CALLS, LIVE, INFLOW_SOURCES, QUICK_TAGS, REGIONS, BOOKINGS, USERS].toSorted(),
    );
    expect(screen.getByRole('navigation', { name: '메뉴' })).toBeInTheDocument();
  });

  it('받아 오는 동안에는 틀만 보이고 화면 자리에 불러오는 표시가 뜬다', async () => {
    const app = createTestApp();
    let respond: (response: Response) => void = () => undefined;
    app.server.on(
      'POST',
      REFRESH,
      async () =>
        new Promise<Response>((resolve) => {
          respond = resolve;
        }),
    );
    render(app.element);
    let started: Promise<void> = Promise.resolve();
    act(() => {
      started = app.auth.start();
    });

    expect(await screen.findByRole('status', { name: '불러오는 중' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { level: 1 })).not.toBeInTheDocument();

    await act(async () => {
      respond(json(200, serverResponses.tokenRefresh));
      await started;
    });

    expect(screen.getByRole('heading', { level: 1, name: '상담' })).toBeInTheDocument();
  });

  it('보관해 둔 갱신 토큰이 거절되면 로그인 창으로 바뀌고 다시 로그인하라고 알린다', async () => {
    const app = createTestApp();
    app.server.on('POST', REFRESH, () => failure(401, 'REFRESH_TOKEN_INVALID'));
    render(app.element);
    await app.start();

    expect(app.auth.getState()).toStrictEqual({ status: 'signed-out', expired: true });
    expect(desktop.setWindowMode).toHaveBeenLastCalledWith('login');
    expect(screen.getByRole('status')).toHaveTextContent('다시 로그인해 주세요');
  });

  it('서버에 닿지 못하면 로그인을 풀지 않고 연결 끊김을 알린다. 다시 연결하면 이어 간다', async () => {
    const user = userEvent.setup();
    const app = createTestApp();
    app.server.on('POST', REFRESH, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    render(app.element);
    await app.start();

    expect(app.auth.getState()).toStrictEqual({ status: 'unreachable' });
    expect(desktop.setWindowMode).toHaveBeenLastCalledWith('main');
    expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김');

    app.server.on('POST', REFRESH, () => json(200, serverResponses.tokenRefresh));
    await user.click(screen.getByRole('button', { name: '다시 연결' }));

    expect(await screen.findByRole('heading', { level: 1, name: '상담' })).toBeInTheDocument();
    expect(app.auth.getState()).toMatchObject({ status: 'signed-in' });
  });

  it('토큰은 받았는데 내 정보를 못 받아도 연결 끊김으로 본다', async () => {
    const app = createTestApp();
    app.server.on('GET', ME, () => failure(500, 'INTERNAL_SERVER_ERROR'));
    render(app.element);
    await app.start();

    expect(app.auth.getState()).toStrictEqual({ status: 'unreachable' });
  });

  it('토큰은 받았는데 서버가 내 정보를 내주지 않으면(없어진 계정) 세션을 끝내고 로그인 창으로 간다', async () => {
    const app = createTestApp();
    app.server.on('GET', ME, () => failure(404, 'USER_NOT_FOUND'));
    render(app.element);
    await app.start();

    expect(app.auth.getState()).toStrictEqual({ status: 'signed-out', expired: true });
    expect(app.api.session.isSignedIn()).toBe(false);
    expect(app.server.count('POST', LOGOUT)).toBe(1);
    expect(screen.getByRole('status')).toHaveTextContent('다시 로그인해 주세요');
  });
});

describe('켤 때 서버에 닿지 못했으면', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  // 서버가 돌아올 때까지 갱신 요청을 실패시킨다.
  async function startUnreachable(): Promise<ReturnType<typeof createTestApp>> {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const app = createTestApp();
    app.server.on('POST', REFRESH, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    render(app.element);
    await act(async () => {
      await app.auth.start();
    });
    return app;
  }

  async function wait(ms: number): Promise<void> {
    await act(async () => {
      await vi.advanceTimersByTimeAsync(ms);
    });
  }

  it('누가 누르지 않아도 뒤에서 다시 해 본다: 1 · 2 · 4 · 8 · 15 · 30초, 그 뒤로는 30초마다 계속', async () => {
    const app = await startUnreachable();

    expect(app.server.count('POST', REFRESH)).toBe(1);

    // 기다리는 시간이 다 차기 1밀리초 전과 다 찼을 때의 갱신 요청 수.
    const counts: (readonly [number, number])[] = [];
    await [1, 2, 4, 8, 15, 30, 30, 30].reduce(async (previous, seconds) => {
      await previous;
      await wait(seconds * 1000 - 1);
      const before = app.server.count('POST', REFRESH);
      await wait(1);
      counts.push([before, app.server.count('POST', REFRESH)]);
    }, Promise.resolve());

    expect(counts).toStrictEqual([
      [1, 2],
      [2, 3],
      [3, 4],
      [4, 5],
      [5, 6],
      [6, 7],
      [7, 8],
      [8, 9],
    ]);
    expect(app.auth.getState()).toStrictEqual({ status: 'unreachable' });
  });

  it('다시 해 보는 동안 화면은 "서버 연결 끊김" 그대로다. 불러오는 표시로 번쩍이지 않는다', async () => {
    const app = await startUnreachable();
    const seen: string[] = [];
    app.auth.subscribe(() => {
      seen.push(app.auth.getState().status);
    });

    await wait(1000 + 2000);

    expect(seen).toStrictEqual([]);
    expect(screen.getByRole('alert')).toHaveTextContent('서버 연결 끊김');
  });

  it('서버가 돌아오면 스스로 로그인돼 상담 화면이 뜬다', async () => {
    const app = await startUnreachable();
    app.server.on('POST', REFRESH, () => json(200, serverResponses.tokenRefresh));

    await wait(1000);
    vi.useRealTimers();

    expect(await screen.findByRole('heading', { level: 1, name: '상담' })).toBeInTheDocument();
    expect(app.auth.getState()).toMatchObject({ status: 'signed-in' });
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('다시 해 보다가 갱신 토큰이 거절되면 로그인 창으로 간다. 더는 해 보지 않는다', async () => {
    const app = await startUnreachable();
    app.server.on('POST', REFRESH, () => failure(401, 'REFRESH_TOKEN_INVALID'));

    await wait(1000);

    expect(app.auth.getState()).toStrictEqual({ status: 'signed-out', expired: true });

    await wait(60_000);

    expect(app.server.count('POST', REFRESH)).toBe(2);
  });

  it('내 정보만 못 받는 동안에는 받아 둔 토큰으로 다시 묻는다. 갱신 토큰을 또 돌리지 않는다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const app = createTestApp();
    app.server.on('GET', ME, () => failure(500, 'INTERNAL_SERVER_ERROR'));
    render(app.element);
    await act(async () => {
      await app.auth.start();
    });

    await wait(1000 + 2000);

    expect(app.server.count('GET', ME)).toBe(3);
    expect(app.server.count('POST', REFRESH)).toBe(1);
  });

  it('메뉴에서 로그아웃할 수 있다', async () => {
    const user = userEvent.setup();
    const app = createTestApp();
    app.server.on('POST', REFRESH, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    render(app.element);
    await app.start();

    await user.click(screen.getByRole('button', { name: '메뉴' }));
    await user.click(await screen.findByRole('menuitem', { name: '로그아웃' }));

    expect(app.auth.getState()).toStrictEqual({ status: 'signed-out', expired: false });
    expect(app.api.session.isSignedIn()).toBe(false);
    expect(screen.getByRole('button', { name: '로그인' })).toBeInTheDocument();
  });

  it('로그아웃한 뒤로는 다시 해 보지 않는다', async () => {
    const app = await startUnreachable();
    await act(async () => {
      await app.auth.logout();
    });
    const sent = app.server.count('POST', REFRESH);

    await wait(60_000);

    expect(app.server.count('POST', REFRESH)).toBe(sent);
    expect(app.auth.getState()).toStrictEqual({ status: 'signed-out', expired: false });
  });
});

describe('쓰는 중에', () => {
  it('1분마다 내 정보를 다시 받는다. 달라졌을 때만 알린다', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
    const app = createTestApp();
    render(app.element);
    await app.start();
    const asked = app.server.count('GET', ME);
    let told = 0;
    app.auth.subscribe(() => {
      told += 1;
    });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(PROFILE_REFRESH_MS);
    });

    expect(app.server.count('GET', ME)).toBe(asked + 1);
    expect(told).toBe(0);

    app.server.on('GET', ME, () =>
      json(200, { success: true, data: { ...serverResponses.me.data, name: '김상담2' } }),
    );
    await act(async () => {
      await vi.advanceTimersByTimeAsync(PROFILE_REFRESH_MS);
    });
    vi.useRealTimers();

    expect(told).toBe(1);
    expect(app.auth.getState()).toMatchObject({
      status: 'signed-in',
      profile: { name: '김상담2' },
    });
  });

  it('세션이 끊기면(갱신 거절) 로그인 창으로 바뀌고 다시 로그인하라고 알린다', async () => {
    const app = createTestApp();
    render(app.element);
    await app.start();
    // 접근 토큰은 서버가 버렸고 갱신도 거절된다 — 다른 곳에서 세션이 끊긴 상황.
    app.server.on('GET', ME, () => failure(401, 'UNAUTHORIZED_ACCESS'));
    app.server.on('POST', REFRESH, () => failure(401, 'REFRESH_TOKEN_INVALID'));

    await act(async () => {
      await app.api.me.get().catch(() => undefined);
    });

    expect(app.auth.getState()).toStrictEqual({ status: 'signed-out', expired: true });
    expect(desktop.setWindowMode).toHaveBeenLastCalledWith('login');
    expect(screen.getByRole('status')).toHaveTextContent('다시 로그인해 주세요');
  });
});

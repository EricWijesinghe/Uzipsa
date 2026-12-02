import { failure, serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LIVE, LIVE_CALLS, QUIET } from '../live/test-live-store';

import { CALLS, pageOf, setUpDesk, TWO_CALLS } from './test-desk';

import type { DeskFixture } from './test-desk';

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있고 오늘 목록을 받은 앱.
async function running(snapshot?: unknown): Promise<DeskFixture> {
  const fixture = setUpDesk(snapshot);
  fixture.server.on('GET', CALLS, () => success(pageOf(TWO_CALLS)));
  await fixture.auth.start();
  await settle();
  return fixture;
}

function callIds(fixture: DeskFixture): number[] {
  return fixture.today.getState().calls.map((call) => call.callId);
}

function listRequests(fixture: DeskFixture): Record<string, string>[] {
  return fixture.server.requests
    .filter((request) => request.path === CALLS)
    .map((request) => Object.fromEntries(request.query));
}

describe('오늘 들어온 전화', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    // 서버 시각(견본)과 같은 날 낮. 날짜가 걸린 테스트는 따로 맞춘다.
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('받기', () => {
    it('로그인하면 오늘 하루의 전화를 받는다', async () => {
      const fixture = await running();

      expect(fixture.today.getState().loaded).toBe(true);
      expect(callIds(fixture)).toStrictEqual([101, 103]);
      expect(listRequests(fixture)).toStrictEqual([
        { from: '2026-11-10', to: '2026-11-10', page: '0', size: '100' },
      ]);
    });

    it('로그인하지 않았으면 받지 않는다', async () => {
      const fixture = setUpDesk();
      fixture.server.on('POST', '/v1/auth/refresh', () => failure(401, 'REFRESH_TOKEN_INVALID'));

      await fixture.auth.start();
      await settle();

      expect(fixture.today.getState()).toStrictEqual({ loaded: false, calls: [] });
      expect(listRequests(fixture)).toHaveLength(0);
    });

    it('한 번에 다 오지 않으면 끝까지 이어서 받는다', async () => {
      const fixture = setUpDesk();
      const [first, second] = TWO_CALLS;
      fixture.server.on('GET', CALLS, (request) =>
        success(
          pageOf(
            [request.query.get('page') === '0' ? first : second],
            Number(request.query.get('page')),
            2,
          ),
        ),
      );

      await fixture.auth.start();
      await settle();

      expect(callIds(fixture)).toStrictEqual([101, 103]);
      expect(listRequests(fixture).map((query) => query['page'])).toStrictEqual(['0', '1']);
    });

    it('날짜는 PC 의 시간대가 아니라 서버 달력으로 센다', async () => {
      // 한국 시간으로는 11일 0시 30분, 세계 표준시로는 아직 10일이다.
      vi.setSystemTime(new Date('2026-11-10T15:30:00Z'));
      const fixture = await running({ ...QUIET, serverTime: '2026-11-11T00:30:00' });

      expect(listRequests(fixture)[0]).toMatchObject({ from: '2026-11-11', to: '2026-11-11' });
    });

    it('PC 시계가 서버와 다른 날을 가리키고 있었으면, 서버 시각을 알게 된 뒤 그날 것으로 다시 받는다', async () => {
      // PC 는 9일 밤이라고 알고 있지만 서버는 10일 낮이다. 서버 시각은 실시간 목록이 와야 안다.
      vi.setSystemTime(new Date('2026-11-09T23:00:00+09:00'));
      const fixture = setUpDesk();
      let answer: (response: Response) => void = () => undefined;
      fixture.server.on(
        'GET',
        LIVE,
        async () =>
          new Promise<Response>((resolve) => {
            answer = resolve;
          }),
      );
      await fixture.auth.start();
      await settle();

      expect(listRequests(fixture).map((query) => query['from'])).toStrictEqual(['2026-11-09']);

      answer(success(QUIET));
      await vi.advanceTimersByTimeAsync(300);

      expect(listRequests(fixture).map((query) => query['from'])).toStrictEqual([
        '2026-11-09',
        '2026-11-10',
      ]);
    });
  });

  describe('다시 받기', () => {
    it('통화가 끝나 실시간 목록에서 빠지면 다시 받는다. 잇달아 빠져도 한 번만 받는다', async () => {
      const fixture = await running(serverResponses.live.data);

      fixture.stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, payload: { callId: 101 } });
      fixture.stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, payload: { callId: 103 } });
      await settle();

      expect(listRequests(fixture)).toHaveLength(1);

      await vi.advanceTimersByTimeAsync(300);

      expect(listRequests(fixture)).toHaveLength(2);
    });

    it('끝 신호 없이 시간이 지나 목록에서 빠진 통화도 다시 받게 한다', async () => {
      const fixture = await running(serverResponses.live.data);

      // 견본의 두 통화는 서버 시각 14:06:30 에 목록에서 빠진다(받은 지 83초 뒤).
      await vi.advanceTimersByTimeAsync(83_000 + 300);

      expect(listRequests(fixture)).toHaveLength(2);
    });

    it('목록에 새 통화가 들어오는 것만으로는 다시 받지 않는다', async () => {
      const fixture = await running();

      fixture.stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      await vi.advanceTimersByTimeAsync(1000);

      expect(listRequests(fixture)).toHaveLength(1);
    });

    it('처음 연결됐을 때는 다시 받지 않고, 끊겼다 다시 연결되면 다시 받는다', async () => {
      const fixture = await running();
      await vi.advanceTimersByTimeAsync(1000);

      expect(listRequests(fixture)).toHaveLength(1);

      fixture.stomp.drop();
      await vi.advanceTimersByTimeAsync(1000 + 300);

      expect(listRequests(fixture)).toHaveLength(2);
    });

    it('못 받았으면 앞의 목록을 그대로 두고 5초 뒤에 다시 받는다', async () => {
      const fixture = await running(serverResponses.live.data);
      fixture.server.on('GET', CALLS, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      fixture.server.on('GET', LIVE, () => success(QUIET));

      fixture.stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, payload: { callId: 101 } });
      await vi.advanceTimersByTimeAsync(300);

      expect(callIds(fixture)).toStrictEqual([101, 103]);

      fixture.server.on('GET', CALLS, () => success(pageOf([TWO_CALLS[0]])));
      await vi.advanceTimersByTimeAsync(5000);

      expect(callIds(fixture)).toStrictEqual([101]);
    });

    it('서버 달력의 날이 바뀌면 새 날 것으로 다시 받는다', async () => {
      vi.setSystemTime(new Date('2026-11-10T23:59:00+09:00'));
      const fixture = await running({ ...QUIET, serverTime: '2026-11-10T23:59:00' });

      await vi.advanceTimersByTimeAsync(60_000 + 300);

      expect(listRequests(fixture).map((query) => query['from'])).toStrictEqual([
        '2026-11-10',
        '2026-11-11',
      ]);
    });

    it('통화를 고친 뒤 다시 받으라고 하면 다시 받는다. 잇달아 불러도 한 번만 받는다', async () => {
      const fixture = await running();

      fixture.today.reload();
      fixture.today.reload();
      await vi.advanceTimersByTimeAsync(300);

      expect(listRequests(fixture)).toHaveLength(2);
    });

    it('바뀔 때마다 듣는 쪽에 알린다', async () => {
      const fixture = await running(serverResponses.live.data);
      let changes = 0;
      fixture.today.subscribe(() => {
        changes += 1;
      });

      fixture.stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, payload: { callId: 101 } });
      await vi.advanceTimersByTimeAsync(300);

      expect(changes).toBe(1);
    });
  });

  describe('로그아웃', () => {
    it('목록을 비우고 더 받지 않는다 — 다음 사람이 앞사람의 목록을 보지 않는다', async () => {
      const fixture = await running(serverResponses.live.data);
      fixture.server.on('POST', '/v1/auth/logout', () => success());

      await fixture.auth.logout();
      await vi.advanceTimersByTimeAsync(24 * 60 * 60 * 1000);

      expect(fixture.today.getState()).toStrictEqual({ loaded: false, calls: [] });
      expect(listRequests(fixture)).toHaveLength(1);
    });
  });
});

import { failure, json, serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import {
  callIds,
  cardStatuses,
  LIVE,
  LIVE_CALLS,
  MY_CALLS,
  QUIET,
  REFRESH,
  setUpLive,
} from './test-live-store';

import type { LiveFixture } from './test-live-store';

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있고 실시간 연결이 붙어 서버와 맞춘 앱.
async function running(snapshot: unknown = QUIET): Promise<LiveFixture> {
  const fixture = setUpLive();
  fixture.server.on('GET', LIVE, () => success(snapshot));
  await fixture.auth.start();
  await settle();
  return fixture;
}

describe('실시간 통화 목록과 내 자리 카드', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    // PC 시계는 서버보다 다섯 시간쯤 늦다. 시각 계산이 PC 시계에 기대면 테스트가 깨진다.
    vi.setSystemTime(new Date('2026-11-10T09:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('붙기', () => {
    it('로그인하면 붙고, 실시간 목록 API 로 화면을 맞춘다', async () => {
      const { live, stomp, shown } = await running(serverResponses.live.data);

      expect(stomp.openCount()).toBe(1);
      expect(live.getState()).toMatchObject({ connection: 'online', synced: true });
      expect(callIds(live)).toStrictEqual([101, 103]);
      expect(cardStatuses(live)).toStrictEqual(['101 RINGING', '102 ANSWERED']);
      // 처음 붙는 동안은 아무것도 알리지 않는다 — 켤 때마다 "다시 연결하는 중"이 번쩍이지 않는다.
      expect(shown).toStrictEqual(['online']);
    });

    it('로그인하지 않았으면 붙지 않는다', async () => {
      const { auth, live, stomp, shown } = setUpLive(null);

      await auth.start();
      await settle();

      expect(stomp.connections).toHaveLength(0);
      expect(live.getState()).toMatchObject({ connection: 'idle', synced: false });
      expect(shown).toStrictEqual([]);
    });

    it('"지금"은 서버 시각으로 센다', async () => {
      const { live } = await running();

      expect(live.now()).toStrictEqual(new Date('2026-11-10T14:05:00+09:00'));

      await vi.advanceTimersByTimeAsync(7000);

      expect(live.now()).toStrictEqual(new Date('2026-11-10T14:05:07+09:00'));
    });
  });

  describe('메시지', () => {
    it('내 자리가 울리면 카드가 생기고, 통화가 끝나면 결과가 바뀐다', async () => {
      const { live, stomp } = await running();

      stomp.send(MY_CALLS, serverMessages.callRing);
      await settle();

      expect(cardStatuses(live)).toStrictEqual(['101 RINGING']);

      stomp.send(MY_CALLS, serverMessages.callEnded);
      await settle();

      expect(cardStatuses(live)).toStrictEqual(['101 ANSWERED']);
    });

    it('실시간 목록에 넣고 뺀다', async () => {
      const { live, stomp } = await running();

      stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      stomp.send(LIVE_CALLS, serverMessages.liveUpsertUnlocated);
      await settle();

      expect(callIds(live)).toStrictEqual([101, 103]);

      // 견본의 종료 메시지는 3분 뒤 것이다. 둘 다 아직 목록에 있을 시각으로 당겨 보낸다.
      stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, serverTime: '2026-11-10T14:05:10' });
      await settle();

      expect(callIds(live)).toStrictEqual([103]);
    });

    it('바뀔 때마다 듣는 쪽에 알린다', async () => {
      const { live, stomp } = await running();
      let changes = 0;
      const stop = live.subscribe(() => {
        changes += 1;
      });

      stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      await settle();
      stop();
      stomp.send(LIVE_CALLS, serverMessages.liveRemove);
      await settle();

      expect(changes).toBe(1);
    });
  });

  describe('목록에서 빠지는 시점', () => {
    it('끝 신호가 없는 통화는 서버 시각으로 빠질 시각이 되면 목록에서 뺀다', async () => {
      // 서버 시각 14:05:07 에 받았고, 101 은 14:06:30 · 103 도 14:06:30 에 빠진다.
      const { live } = await running(serverResponses.live.data);

      await vi.advanceTimersByTimeAsync(82_000);

      expect(callIds(live)).toStrictEqual([101, 103]);

      await vi.advanceTimersByTimeAsync(1000);

      expect(callIds(live)).toStrictEqual([]);
    });

    it('빠질 시각이 늦춰지면(다시 울림) 그때까지 남는다', async () => {
      const { live, stomp } = await running(serverResponses.live.data);

      // 14:05:04 에 온 메시지: 101 이 14:06:34 까지 보인다.
      stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      await vi.advanceTimersByTimeAsync(89_000);

      expect(callIds(live)).toStrictEqual([101]);

      await vi.advanceTimersByTimeAsync(2000);

      expect(callIds(live)).toStrictEqual([]);
    });
  });

  describe('끊겼다 다시 붙을 때', () => {
    it('끊긴 동안은 맞지 않는 것으로 두고, 다시 붙으면 실시간 목록 API 로 따라잡는다', async () => {
      const { live, server, stomp } = await running(serverResponses.live.data);
      server.on('GET', LIVE, () => success({ ...QUIET, serverTime: '2026-11-10T14:05:30' }));

      stomp.drop();
      await settle();

      expect(live.getState()).toMatchObject({ connection: 'reconnecting', synced: false });
      expect(callIds(live)).toStrictEqual([101, 103]);

      await vi.advanceTimersByTimeAsync(1000);

      expect(live.getState()).toMatchObject({ connection: 'online', synced: true });
      expect(callIds(live)).toStrictEqual([]);
      expect(server.count('GET', LIVE)).toBe(2);
    });

    it('끊긴 동안 끝난 통화의 카드는 결과를 따로 물어 맞춘다. 이미 끝난 카드는 그대로 둔다', async () => {
      const { live, server, stomp } = await running(serverResponses.live.data);
      server.on('GET', LIVE, () => success(QUIET));
      server.on('GET', '/v1/desk/calls/101', () => json(200, serverResponses.callDetail));

      stomp.drop();
      await vi.advanceTimersByTimeAsync(1000);

      expect(cardStatuses(live)).toStrictEqual(['101 ANSWERED', '102 ANSWERED']);
      expect(live.getState().cards[0]?.card).toMatchObject({
        answeredByName: '김상담',
        myPhone: { label: '자리 2' },
      });
      expect(server.count('GET', '/v1/desk/calls/102')).toBe(0);
    });

    it('결과를 못 물어 왔으면 카드를 그대로 두고, 다음에 붙을 때 다시 묻는다', async () => {
      const { live, server, stomp } = await running(serverResponses.live.data);
      server.on('GET', LIVE, () => success(QUIET));

      stomp.drop();
      await vi.advanceTimersByTimeAsync(1000);

      expect(cardStatuses(live)).toStrictEqual(['101 RINGING', '102 ANSWERED']);

      server.on('GET', '/v1/desk/calls/101', () => json(200, serverResponses.callDetail));
      stomp.drop();
      await vi.advanceTimersByTimeAsync(2000);

      expect(cardStatuses(live)).toStrictEqual(['101 ANSWERED', '102 ANSWERED']);
    });

    it('실시간 목록을 못 받으면 3초 뒤에 다시 받는다. 그동안 온 메시지는 붙잡지 않고 바로 반영한다', async () => {
      const fixture = setUpLive();
      fixture.server.on('GET', LIVE, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await fixture.auth.start();
      await settle();

      fixture.stomp.send(MY_CALLS, serverMessages.callRing);
      await settle();

      expect(fixture.live.getState()).toMatchObject({ connection: 'online', synced: false });
      expect(cardStatuses(fixture.live)).toStrictEqual(['101 RINGING']);

      fixture.server.on('GET', LIVE, () => success(serverResponses.live.data));
      await vi.advanceTimersByTimeAsync(3000);

      expect(fixture.live.getState().synced).toBe(true);
      expect(fixture.server.count('GET', LIVE)).toBe(2);
    });
  });

  describe('목록을 받아 오는 동안 온 메시지', () => {
    async function whileSyncing(): Promise<
      LiveFixture & { readonly answer: (body: unknown) => void }
    > {
      const fixture = setUpLive();
      let respond: (response: Response) => void = () => undefined;
      fixture.server.on(
        'GET',
        LIVE,
        async () =>
          new Promise<Response>((resolve) => {
            respond = resolve;
          }),
      );
      await fixture.auth.start();
      await settle();
      return {
        ...fixture,
        answer: (body) => {
          respond(success(body));
        },
      };
    }

    it('받아 온 목록보다 나중에 만들어진 메시지는 목록을 반영한 뒤에도 남는다', async () => {
      const { live, stomp, answer } = await whileSyncing();

      // 14:05:04 에 울렸다. 목록은 14:05:00 에 만들어져 이 통화를 모른다.
      stomp.send(MY_CALLS, serverMessages.callRing);
      stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      await settle();

      expect(cardStatuses(live)).toStrictEqual(['101 RINGING']);

      answer(QUIET);
      await settle();

      expect(live.getState().synced).toBe(true);
      expect(cardStatuses(live)).toStrictEqual(['101 RINGING']);
      expect(callIds(live)).toStrictEqual([101]);
    });

    it('받아 온 목록보다 먼저 만들어진 메시지는 목록이 이긴다', async () => {
      const { live, stomp, answer } = await whileSyncing();

      // 14:05:00 에 103 이 목록에 들어왔다는 메시지. 14:05:07 에 만든 목록에는 103 이 이미 없다.
      stomp.send(LIVE_CALLS, serverMessages.liveUpsertUnlocated);
      await settle();

      expect(callIds(live)).toStrictEqual([103]);

      answer({ ...QUIET, serverTime: '2026-11-10T14:05:07' });
      await settle();

      expect(callIds(live)).toStrictEqual([]);
    });
  });

  describe('연결 상태', () => {
    it('끊김 · 다시 붙음을 알림 영역 아이콘에 알린다', async () => {
      const { stomp, shown } = await running();
      stomp.mode('down');

      stomp.drop();
      await vi.advanceTimersByTimeAsync(30_000);
      stomp.mode('open');
      await vi.advanceTimersByTimeAsync(30_000);

      expect(shown).toStrictEqual(['online', 'reconnecting', 'offline', 'online']);
    });

    it('"다시 연결"은 기다리지 않고 바로 붙어 본다', async () => {
      const { live, stomp } = await running();
      stomp.mode('down');
      stomp.drop();
      await vi.advanceTimersByTimeAsync(40_000);
      stomp.mode('open');

      live.retry();
      await settle();

      expect(live.getState()).toMatchObject({ connection: 'online', synced: true });
    });

    it('켤 때 서버에 닿지 못했으면 끊김으로 알리고, "다시 연결"은 로그인부터 다시 한다', async () => {
      const { auth, live, server, shown } = setUpLive();
      server.on('POST', REFRESH, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await auth.start();
      await settle();

      expect(live.getState().connection).toBe('offline');

      server.on('POST', REFRESH, () => json(200, serverResponses.tokenRefresh));
      live.retry();
      await settle();

      expect(auth.getState().status).toBe('signed-in');
      expect(shown).toStrictEqual(['offline', 'idle', 'online']);
    });
  });

  describe('상담사가 고친 칸', () => {
    it('내 카드에 바로 옮기고 듣는 쪽에 알린다. 없는 카드면 알리지 않는다', async () => {
      const fixture = await running();
      fixture.stomp.send(MY_CALLS, serverMessages.callRingBare);
      await settle();
      let changes = 0;
      fixture.live.subscribe(() => {
        changes += 1;
      });

      fixture.live.patchCard(104, { brandId: 2, brandName: '나브랜드' });
      fixture.live.patchCard(999, { brandName: '나브랜드' });

      expect(fixture.live.getState().cards[0]?.card).toMatchObject({
        callId: 104,
        status: 'RINGING',
        brandName: '나브랜드',
      });
      expect(changes).toBe(1);
    });
  });

  describe('로그아웃', () => {
    it('연결을 닫고 목록과 카드를 비운다 — 다음 사람이 앞사람의 카드를 보지 않는다', async () => {
      const { auth, live, stomp, shown } = await running(serverResponses.live.data);

      await auth.logout();
      await vi.advanceTimersByTimeAsync(120_000);

      expect(stomp.openCount()).toBe(0);
      expect(live.getState()).toStrictEqual({
        calls: [],
        cards: [],
        connection: 'idle',
        synced: false,
      });
      expect(shown).toStrictEqual(['online', 'idle']);
    });

    it('다시 로그인하면 다시 붙는다', async () => {
      const { auth, live, server, stomp } = await running();
      server.on('POST', '/v1/auth/staff/login', () => json(200, serverResponses.login));
      await auth.logout();

      await auth.login({ loginId: 'agent02', password: 'password1' });
      await settle();

      expect(stomp.openCount()).toBe(1);
      expect(live.getState()).toMatchObject({ connection: 'online', synced: true });
    });
  });
});

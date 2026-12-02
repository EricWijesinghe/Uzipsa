import { serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LIVE, LIVE_CALLS, MY_CALLS, QUIET } from '../live/test-live-store';

import { startPopupFeed } from './popup-feed';
import { setUpDesk } from './test-desk';

import type { PopupAction, PopupFeed } from '../../../shared/popup';
import type { DeskFixture } from './test-desk';

// 견본의 울림 카드: 101(가브랜드 · 광주, 전에 한 번 온 번호), 104(모르는 050 · 번호를 숨긴 전화).
const RING_101 = serverMessages.callRing;
const RING_104 = serverMessages.callRingBare;

interface Feed extends DeskFixture {
  // 알림창에 넘긴 것(넘길 때마다 하나씩).
  readonly feeds: PopupFeed[];
  // 알림창에서 한 일이 온 것처럼 한다.
  readonly act: (action: PopupAction) => void;
  readonly showDesk: ReturnType<typeof vi.fn<() => void>>;
  readonly stop: () => void;
}

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있고, 알림창에 카드를 넘기고 있는 앱.
async function running(): Promise<Feed> {
  const fixture = setUpDesk();
  const feeds: PopupFeed[] = [];
  let listener: (action: PopupAction) => void = () => undefined;
  const showDesk = vi.fn<() => void>();
  const stop = startPopupFeed({
    live: fixture.live,
    tabs: fixture.tabs,
    show: (feed) => {
      feeds.push(feed);
    },
    onAction: (next) => {
      listener = next;
      return () => {
        listener = () => undefined;
      };
    },
    showDesk,
  });
  await fixture.auth.start();
  await settle();
  return {
    ...fixture,
    feeds,
    showDesk,
    stop,
    act: (action) => {
      listener(action);
    },
  };
}

async function receive(feed: Feed, destination: string, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    feed.stomp.send(destination, message);
  }
  await settle();
}

// 지금 알림창에 보이는 카드를 "통화번호 상태" 로 적는다.
function cards(feed: Feed): string[] {
  return (feed.feeds.at(-1)?.cards ?? []).map((card) => `${card.callId} ${card.status}`);
}

describe('알림창에 넘기는 카드', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    // PC 시계는 서버(견본 14:05)보다 다섯 시간쯤 늦다.
    vi.setSystemTime(new Date('2026-11-10T09:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('보이기', () => {
    it('울리는 통화가 없으면 카드가 없다', async () => {
      const feed = await running();

      expect(cards(feed)).toStrictEqual([]);
    });

    it('내 자리가 울리면 그 통화의 카드를 넘긴다. 알림창이 그리는 칸만, 시각은 숫자로 옮긴다', async () => {
      const feed = await running();

      await receive(feed, MY_CALLS, RING_101);

      expect(feed.feeds.at(-1)?.cards).toStrictEqual([
        {
          callId: 101,
          status: 'RINGING',
          statusDetail: null,
          ringingSince: new Date('2026-11-10T14:05:00+09:00').getTime(),
          talkingSince: null,
          pickedUp: false,
          seat: '자리 2',
          brandName: '가브랜드',
          regionName: '광주',
          district: '북구',
          inflowSourceName: '네이버',
          virtualNumber: '050712345678',
          callerNumber: '01012345678',
          previousCallCount: 1,
          lastCall: {
            startedAt: new Date('2026-11-07T14:05:00+09:00').getTime(),
            status: 'ANSWERED',
            answeredByName: '김상담',
            memo: '32평 견적 안내',
          },
        },
      ]);
    });

    it('모르는 050 으로 온 번호를 숨긴 전화는 빈 칸으로 넘긴다', async () => {
      const feed = await running();

      await receive(feed, MY_CALLS, RING_104);

      expect(feed.feeds.at(-1)?.cards[0]).toMatchObject({
        callId: 104,
        brandName: null,
        regionName: null,
        callerNumber: null,
        previousCallCount: 0,
        lastCall: null,
      });
    });

    it('울린 순서대로 넘긴다 — 새 통화가 맨 뒤(알림창의 맨 아래)다', async () => {
      const feed = await running();

      await receive(feed, MY_CALLS, RING_101, RING_104);

      expect(cards(feed)).toStrictEqual(['101 RINGING', '104 RINGING']);
    });

    it('몇 초째 울리는지는 우리 서버가 받은 시각에서 센다. 서버 시각이 PC 시각보다 얼마나 앞서는지도 넘긴다', async () => {
      const feed = await running();

      // 업체가 적은 통화 시작 시각(14:05:00)보다 2초 뒤에 우리 서버가 받았다.
      await receive(feed, LIVE_CALLS, {
        ...serverMessages.liveUpsert,
        payload: { ...serverMessages.liveUpsert.payload, receivedAt: '2026-11-10T14:05:02' },
      });
      await receive(feed, MY_CALLS, RING_101);
      const last = feed.feeds.at(-1);

      expect(last?.cards[0]?.ringingSince).toBe(new Date('2026-11-10T14:05:02+09:00').getTime());
      // 견본의 서버 시각은 14:05 쯤, PC 는 09:00 이다.
      expect(Math.round((last?.clockOffsetMs ?? 0) / 60_000)).toBe(5 * 60 + 5);
    });

    it('같은 내용이면 다시 넘기지 않는다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101);
      const count = feed.feeds.length;

      await receive(feed, MY_CALLS, RING_101);
      await vi.advanceTimersByTimeAsync(3000);

      expect(feed.feeds).toHaveLength(count);
    });
    it('서버 시각과의 차이가 조금 흔들리는 것으로는 다시 넘기지 않는다. 크게 달라지면 넘긴다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101);
      const count = feed.feeds.length;
      const offset = feed.feeds.at(-1)?.clockOffsetMs ?? 0;

      // 메시지마다 실려 오는 서버 시각은 오는 데 걸린 시간만큼 들쭉날쭉하다.
      await receive(feed, MY_CALLS, { ...RING_101, serverTime: '2026-11-10T14:05:04.300' });

      expect(feed.feeds).toHaveLength(count);

      await receive(feed, MY_CALLS, { ...RING_101, serverTime: '2026-11-10T14:05:07' });

      expect(feed.feeds).toHaveLength(count + 1);
      expect((feed.feeds.at(-1)?.clockOffsetMs ?? 0) - offset).toBe(3000);
    });
  });

  describe('상태가 바뀔 때', () => {
    it('다른 자리로 넘어가면 "넘어감"과 지금 울리는 자리로 바뀐다. 사라지지 않는다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101);

      await receive(feed, MY_CALLS, serverMessages.callPassed);
      await receive(feed, LIVE_CALLS, {
        ...serverMessages.liveUpsert,
        payload: {
          ...serverMessages.liveUpsert.payload,
          currentPhoneLabel: '자리 3',
          currentUserName: '박상담',
        },
      });

      expect(feed.feeds.at(-1)?.cards[0]).toMatchObject({
        status: 'PASSED',
        statusDetail: '자리 3 · 박상담',
      });
    });

    it('받으면 "받음"과 받은 사람으로, 못 받고 끝나면 "부재중"으로 바뀐다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, RING_104);

      await receive(feed, MY_CALLS, serverMessages.callEnded, serverMessages.callEndedMissed);

      expect(cards(feed)).toStrictEqual(['101 ANSWERED', '104 MISSED']);
      expect(feed.feeds.at(-1)?.cards[0]?.statusDetail).toBe('김상담');
      expect(feed.feeds.at(-1)?.cards[1]?.statusDetail).toBeNull();
    });

    it('휴대폰으로 받은 전화는 받은 사람 대신 "휴대폰"이다', async () => {
      const feed = await running();
      const { payload } = serverMessages.callEnded;

      await receive(feed, MY_CALLS, RING_101, {
        ...serverMessages.callEnded,
        payload: { ...payload, answeredByName: null, answeredVia: 'MOBILE' },
      });

      expect(feed.feeds.at(-1)?.cards[0]?.statusDetail).toBe('휴대폰');
    });
  });

  describe('닫기', () => {
    it('알림창에서 닫은 카드는 뺀다. 상담 창의 탭은 그대로 남는다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, RING_104);

      feed.act({ type: 'close', callId: 101 });

      expect(cards(feed)).toStrictEqual(['104 RINGING']);
      expect(feed.tabs.getState().tabs.map((tab) => tab.callId)).toStrictEqual([101, 104]);
    });

    it('닫은 카드는 통화가 끝나거나 내용이 바뀌어도 되살아나지 않는다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101);
      feed.act({ type: 'close', callId: 101 });

      await receive(feed, MY_CALLS, serverMessages.callEnded);

      expect(cards(feed)).toStrictEqual([]);
    });

    it('닫은 통화가 내 자리에서 다시 울리면 다시 뜬다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, serverMessages.callPassed);
      feed.act({ type: 'close', callId: 101 });

      await receive(feed, MY_CALLS, RING_101);

      expect(cards(feed)).toStrictEqual(['101 RINGING']);
    });

    it('상담 창에서 탭을 닫으면 알림창의 카드도 사라진다. 그 탭을 목록에서 다시 열어도 카드는 다시 뜨지 않는다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, serverMessages.callEnded);

      feed.tabs.close(101);

      expect(cards(feed)).toStrictEqual([]);

      feed.tabs.open(101);
      await settle();

      expect(feed.tabs.getState().tabs).toHaveLength(1);
      expect(cards(feed)).toStrictEqual([]);
    });

    it('로그아웃하면 카드를 모두 뺀다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, RING_104);

      await feed.auth.logout();

      expect(cards(feed)).toStrictEqual([]);
    });

    it('다시 연결된 뒤에도 닫아 둔 카드는 닫힌 채다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, RING_104);
      feed.act({ type: 'close', callId: 104 });
      feed.server.on('GET', LIVE, () =>
        success({ ...QUIET, myCards: [RING_101.payload, RING_104.payload] }),
      );

      feed.stomp.drop();
      await vi.advanceTimersByTimeAsync(1000);

      expect(cards(feed)).toStrictEqual(['101 RINGING']);
    });
  });

  describe('알림창에서 한 일', () => {
    it('카드를 누르면 그 통화의 탭을 앞에 놓고 상담 화면을 보이고, 그 카드는 닫는다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, RING_104);

      feed.act({ type: 'open', callId: 101 });

      expect(feed.tabs.getState().activeId).toBe(101);
      expect(feed.showDesk).toHaveBeenCalledOnce();
      expect(cards(feed)).toStrictEqual(['104 RINGING']);
    });

    it('닫아 둔 탭의 카드를 누르면 탭을 다시 연다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, RING_104);
      feed.act({ type: 'close', callId: 101 });
      feed.tabs.select(104);

      feed.act({ type: 'open', callId: 104 });

      expect(feed.tabs.getState().activeId).toBe(104);
      expect(cards(feed)).toStrictEqual([]);
    });

    it('"전화 N통 더"를 누르면 상담 화면만 보인다. 카드는 그대로다', async () => {
      const feed = await running();
      await receive(feed, MY_CALLS, RING_101, RING_104);

      feed.act({ type: 'open', callId: null });

      expect(feed.showDesk).toHaveBeenCalledOnce();
      expect(cards(feed)).toStrictEqual(['101 RINGING', '104 RINGING']);
    });

    it('"다시 연결"을 누르면 기다리지 않고 바로 붙어 본다', async () => {
      const feed = await running();
      feed.stomp.mode('down');
      feed.stomp.drop();
      await vi.advanceTimersByTimeAsync(40_000);
      feed.stomp.mode('open');
      const attempts = feed.stomp.connections.length;

      feed.act({ type: 'retry' });
      await settle();

      expect(feed.stomp.connections.length).toBe(attempts + 1);
      expect(feed.live.getState().connection).toBe('online');
    });
  });

  it('그만두면 더 넘기지 않고 알림창에서 한 일도 듣지 않는다', async () => {
    const feed = await running();
    await receive(feed, MY_CALLS, RING_101);
    const count = feed.feeds.length;

    feed.stop();
    await receive(feed, MY_CALLS, RING_104);
    feed.act({ type: 'open', callId: 101 });

    expect(feed.feeds).toHaveLength(count);
    expect(feed.showDesk).not.toHaveBeenCalled();
  });

  it('오늘 목록의 통화(내 자리에서 울리지 않은 지난 통화)를 탭으로 열어도 카드는 없다', async () => {
    const feed = await running();
    feed.server.on('GET', '/v1/desk/calls/101', () => success(serverResponses.callDetail.data));

    feed.tabs.open(101);
    await settle();

    expect(feed.tabs.getState().tabs).toHaveLength(1);
    expect(cards(feed)).toStrictEqual([]);
  });
});

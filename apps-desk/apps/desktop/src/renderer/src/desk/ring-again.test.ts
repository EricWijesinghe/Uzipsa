import { serverMessages } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { startPopupFeed } from './popup-feed';
import { setUpDesk } from './test-desk';

import type { PopupAction, PopupFeed } from '../../../shared/popup';
import type { DeskFixture } from './test-desk';

// 견본의 울림 카드: 101(가브랜드 · 광주), 104(번호를 숨긴 전화).
const RING_101 = serverMessages.callRing;
const RING_104 = serverMessages.callRingBare;
// 프로그램을 다시 켠 자리에는 지난 통화의 카드가 없다. 누가 그 통화를 고치면 고침이, 결과가 늦게 정해지면 끝이 온다.
const UPDATED_101 = { ...RING_101, type: 'CALL_UPDATED' };

interface Running extends DeskFixture {
  // 알림창에 넘긴 것(넘길 때마다 하나씩).
  readonly feeds: PopupFeed[];
  // 알림창에서 한 일이 온 것처럼 한다.
  readonly act: (action: PopupAction) => void;
}

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있고, 알림창에 카드를 넘기고 있는 앱.
async function running(): Promise<Running> {
  const fixture = setUpDesk();
  const feeds: PopupFeed[] = [];
  let listener: (action: PopupAction) => void = () => undefined;
  startPopupFeed({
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
    showDesk: () => undefined,
  });
  await fixture.auth.start();
  await settle();
  return {
    ...fixture,
    feeds,
    act: (action) => {
      listener(action);
    },
  };
}

async function receive(fixture: Running, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    fixture.stomp.send(MY_CALLS, message);
  }
  await settle();
}

// 열린 탭을 "통화번호" 로, 앞에 나온 탭에는 * 를 붙여 적는다.
function tabs(fixture: Running): string[] {
  const { tabs: open, activeId } = fixture.tabs.getState();
  return open.map((tab) => `${tab.callId}${tab.callId === activeId ? ' *' : ''}`);
}

// 지금 알림창에 보이는 카드를 "통화번호 상태" 로 적는다.
function cards(fixture: Running): string[] {
  return (fixture.feeds.at(-1)?.cards ?? []).map((card) => `${card.callId} ${card.status}`);
}

describe('다시 울리는 통화 · 카드가 없는 통화', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  // 끝 신호 없이 다시 걸려 왔거나 그룹을 한 바퀴 돌아온 전화다. 카드는 계속 울리는 중으로 보인다.
  describe('넘어가지 않고 같은 자리에서 또 울릴 때', () => {
    it('울리는 중에 닫은 탭이 다시 열려 앞으로 나온다', async () => {
      const fixture = await running();
      await receive(fixture, RING_101, RING_104);
      fixture.tabs.close(101);

      await receive(fixture, RING_101);

      expect(tabs(fixture)).toStrictEqual(['104', '101 *']);
    });

    it('열려 있는 탭은 앞으로 나온다', async () => {
      const fixture = await running();
      await receive(fixture, RING_101, RING_104);

      await receive(fixture, RING_101);

      expect(tabs(fixture)).toStrictEqual(['101 *', '104']);
    });

    it('닫은 알림창 카드가 다시 뜬다 — 알림창에서 닫았든 탭을 닫았든', async () => {
      const fixture = await running();
      await receive(fixture, RING_101, RING_104);
      fixture.act({ type: 'close', callId: 101 });
      fixture.tabs.close(104);

      expect(cards(fixture)).toStrictEqual([]);

      await receive(fixture, RING_101, RING_104);

      expect(cards(fixture)).toStrictEqual(['101 RINGING', '104 RINGING']);
    });
  });

  // 탭이 닫혀 있는 동안에도 울림이 끝났는지 봐야 한다. 안 보면 돌아온 전화가 "계속 울리던 것"으로 남는다.
  it('울리는 중에 탭을 닫은 통화가 다른 자리로 넘어갔다 돌아오면 알림창에 다시 뜬다', async () => {
    const fixture = await running();
    await receive(fixture, RING_101);
    fixture.tabs.close(101);
    await receive(fixture, serverMessages.callPassed);

    expect(cards(fixture)).toStrictEqual([]);

    await receive(fixture, RING_101);

    expect(cards(fixture)).toStrictEqual(['101 RINGING']);
  });

  it('카드가 없는 통화의 고침 · 끝으로는 탭도 알림창 카드도 생기지 않는다', async () => {
    const fixture = await running();

    await receive(fixture, UPDATED_101, serverMessages.callEnded);

    expect(fixture.tabs.getState()).toStrictEqual({ tabs: [], activeId: null });
    expect(cards(fixture)).toStrictEqual([]);
  });
});

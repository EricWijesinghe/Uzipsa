import { serverMessages } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';
import { ANSWERED_AT, ANSWERED_HERE, ANSWERED_THERE, PICKED_UP, TAKEN } from '../live/test-talking';

import { startPopupFeed } from './popup-feed';
import { setUpDesk } from './test-desk';

import type { PopupCard, PopupFeed } from '../../../shared/popup';
import type { DeskFixture } from './test-desk';

const RING_101 = serverMessages.callRing;

interface Running extends DeskFixture {
  // 알림창에 넘긴 것(넘길 때마다 하나씩).
  readonly feeds: PopupFeed[];
}

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있고, 알림창에 카드를 넘기고 있는 앱.
async function running(): Promise<Running> {
  const fixture = setUpDesk();
  const feeds: PopupFeed[] = [];
  startPopupFeed({
    live: fixture.live,
    tabs: fixture.tabs,
    show: (feed) => {
      feeds.push(feed);
    },
    onAction: () => () => undefined,
    showDesk: () => undefined,
  });
  await fixture.auth.start();
  await settle();
  return { ...fixture, feeds };
}

async function receive(app: Running, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    app.stomp.send(MY_CALLS, message);
  }
  await settle();
}

function popup(app: Running): PopupCard | undefined {
  return app.feeds.at(-1)?.cards[0];
}

describe('통화 중 · 당겨받음일 때 알림창에 넘기는 카드', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('받으면 통화 중으로 바뀌고 받은 때를 넘긴다', async () => {
    const app = await running();
    await receive(app, RING_101);

    await receive(app, ANSWERED_HERE);

    expect(popup(app)).toMatchObject({
      callId: 101,
      status: 'TALKING',
      statusDetail: null,
      talkingSince: ANSWERED_AT.getTime(),
      pickedUp: false,
    });
  });

  it('내가 당겨받은 통화는 울린 적이 없어도 카드가 뜬다', async () => {
    const app = await running();

    await receive(app, PICKED_UP);

    expect(popup(app)).toMatchObject({ status: 'TALKING', pickedUp: true, seat: '자리 2' });
  });

  it('다른 자리가 당겨받으면 "다른 자리에서 당겨받음"과 그 자리 · 사람을 넘긴다', async () => {
    const app = await running();
    await receive(app, RING_101);

    await receive(app, TAKEN);

    expect(popup(app)).toMatchObject({ status: 'TAKEN', statusDetail: '자리 3 · 박상담' });
  });

  it('넘어간 자리에서 받은 통화는 넘어감 그대로이고, 받은 자리 · 사람을 넘긴다', async () => {
    const app = await running();
    await receive(app, RING_101, serverMessages.callPassed);

    await receive(app, ANSWERED_THERE);

    expect(popup(app)).toMatchObject({ status: 'PASSED', statusDetail: '자리 3 · 박상담' });
  });

  it('통화가 끝나면 받음으로 바뀐다', async () => {
    const app = await running();
    await receive(app, RING_101, ANSWERED_HERE);

    await receive(app, serverMessages.callEnded);

    expect(popup(app)).toMatchObject({ status: 'ANSWERED', statusDetail: '김상담' });
  });
});

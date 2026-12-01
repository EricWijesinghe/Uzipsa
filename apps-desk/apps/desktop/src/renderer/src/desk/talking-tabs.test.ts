import { serverMessages } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';
import { ANSWERED_HERE, PICKED_UP, TAKEN } from '../live/test-talking';

import { setUpDesk } from './test-desk';

import type { DeskFixture } from './test-desk';

// 견본의 울림 카드: 101(가브랜드 · 광주), 104(번호를 숨긴 전화). 둘 다 내 자리(자리 2)에서 울린다.
const RING_101 = serverMessages.callRing;
const RING_104 = serverMessages.callRingBare;

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있는 앱.
async function running(): Promise<DeskFixture> {
  const fixture = setUpDesk();
  await fixture.auth.start();
  await settle();
  return fixture;
}

async function receive(app: DeskFixture, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    app.stomp.send(MY_CALLS, message);
  }
  await settle();
}

// 열린 탭을 "통화번호" 로, 앞에 나온 탭에는 * 를 붙여 적는다.
function tabs(app: DeskFixture): string[] {
  const { tabs: open, activeId } = app.tabs.getState();
  return open.map((tab) => `${tab.callId}${tab.callId === activeId ? ' *' : ''}`);
}

describe('통화 중 · 당겨받음의 통화 탭', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('내가 당겨받으면 내 자리에서 울린 적 없는 그 통화가 탭으로 열리고 앞으로 나온다', async () => {
    const app = await running();

    await receive(app, PICKED_UP);

    expect(tabs(app)).toStrictEqual(['101 *']);
  });

  it('다른 통화를 보던 중에 울리던 전화를 받으면 받은 통화의 탭이 앞으로 나온다', async () => {
    const app = await running();
    await receive(app, RING_101, RING_104);
    expect(tabs(app)).toStrictEqual(['101', '104 *']);

    await receive(app, ANSWERED_HERE);

    expect(tabs(app)).toStrictEqual(['101 *', '104']);
  });

  it('닫아 둔 통화를 내가 받으면 다시 열린다', async () => {
    const app = await running();
    await receive(app, RING_101);
    app.tabs.close(101);

    await receive(app, ANSWERED_HERE);

    expect(tabs(app)).toStrictEqual(['101 *']);
  });

  it('다른 자리가 당겨받아도 탭은 남는다. 보던 탭을 빼앗지 않는다', async () => {
    const app = await running();
    await receive(app, RING_101, RING_104);

    await receive(app, TAKEN);

    expect(tabs(app)).toStrictEqual(['101', '104 *']);
  });

  it('통화 중인 카드의 내용이 바뀌어 다시 와도 앞으로 끌어오지 않는다', async () => {
    const app = await running();
    await receive(app, RING_101, ANSWERED_HERE, RING_104);

    await receive(app, { ...ANSWERED_HERE, type: 'CALL_UPDATED' });

    expect(tabs(app)).toStrictEqual(['101', '104 *']);
  });
});

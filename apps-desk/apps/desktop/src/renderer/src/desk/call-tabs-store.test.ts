import { failure, json, serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { detail, summary } from '../live/test-live';
import { LIVE, LIVE_CALLS, MY_CALLS, QUIET } from '../live/test-live-store';

import { setUpDesk } from './test-desk';

import type { DeskFixture } from './test-desk';

const DETAIL = '/v1/desk/calls/101';
// 견본의 울림 카드: 101(가브랜드 · 광주), 104(번호를 숨긴 전화).
const RING_101 = serverMessages.callRing;
const RING_104 = serverMessages.callRingBare;

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

async function running(snapshot?: unknown): Promise<DeskFixture> {
  const fixture = setUpDesk(snapshot);
  await fixture.auth.start();
  await settle();
  return fixture;
}

async function ring(fixture: DeskFixture, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    fixture.stomp.send(MY_CALLS, message);
  }
  await settle();
}

// 열린 탭을 "종류 통화번호" 로, 앞에 나온 탭에는 * 를 붙여 적는다.
function tabs(fixture: DeskFixture): string[] {
  const { tabs: open, activeId } = fixture.tabs.getState();
  return open.map((tab) => `${tab.kind} ${tab.callId}${tab.callId === activeId ? ' *' : ''}`);
}

describe('통화 탭', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('울림 카드', () => {
    it('열린 통화가 없으면 탭도, 앞에 나온 통화도 없다', async () => {
      const fixture = await running();

      expect(fixture.tabs.getState()).toStrictEqual({ tabs: [], activeId: null });
    });

    it('내 자리가 울리면 탭이 열리고 앞으로 나온다', async () => {
      const fixture = await running();

      await ring(fixture, RING_101);

      expect(tabs(fixture)).toStrictEqual(['live 101 *']);
    });

    it('통화를 보고 있는 중에 다른 전화가 울리면 그 탭이 앞으로 나온다', async () => {
      const fixture = await running();

      await ring(fixture, RING_101);
      await ring(fixture, RING_104);

      expect(tabs(fixture)).toStrictEqual(['live 101', 'live 104 *']);
    });

    it('통화가 끝나도 탭은 남는다. 내용만 바뀐다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, RING_104);

      await ring(fixture, serverMessages.callEnded);

      expect(tabs(fixture)).toStrictEqual(['live 101', 'live 104 *']);
      expect(fixture.tabs.getState().tabs[0]).toMatchObject({
        mine: { card: { status: 'ANSWERED', answeredByName: '김상담' } },
      });
    });

    it('다른 자리로 넘어가도 탭은 남고, 내 자리로 돌아와 다시 울리면 앞으로 나온다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, RING_104);

      await ring(fixture, serverMessages.callPassed);

      expect(tabs(fixture)).toStrictEqual(['live 101', 'live 104 *']);
      expect(fixture.tabs.getState().tabs[0]).toMatchObject({ mine: { passed: true } });

      await ring(fixture, RING_101);

      expect(tabs(fixture)).toStrictEqual(['live 101 *', 'live 104']);
    });

    it('켰을 때 이미 내 자리에서 울리고 있던 통화도 탭으로 연다', async () => {
      const fixture = await running(serverResponses.live.data);

      // 견본의 내 카드: 울리는 101, 받고 끝난 102.
      expect(tabs(fixture)).toStrictEqual(['live 101 *', 'live 102']);
    });

    it('탭에 보일 것이 바뀌지 않았으면 듣는 쪽을 깨우지 않는다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);
      let changes = 0;
      fixture.tabs.subscribe(() => {
        changes += 1;
      });

      fixture.stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      fixture.stomp.send(LIVE_CALLS, serverMessages.liveUpsertUnlocated);
      await settle();

      expect(changes).toBe(0);
    });
  });

  describe('닫기', () => {
    it('앞에 나온 탭을 닫으면 그 자리의 다음 탭이, 맨 끝이었으면 그 앞 탭이 앞으로 나온다', async () => {
      const fixture = await running(serverResponses.live.data);
      await ring(fixture, RING_104);
      fixture.tabs.select(102);

      fixture.tabs.close(102);

      expect(tabs(fixture)).toStrictEqual(['live 101', 'live 104 *']);

      fixture.tabs.close(104);

      expect(tabs(fixture)).toStrictEqual(['live 101 *']);
    });

    it('뒤에 있는 탭을 닫아도 앞에 나온 탭은 그대로다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, RING_104);

      fixture.tabs.close(101);

      expect(tabs(fixture)).toStrictEqual(['live 104 *']);
    });

    it('마지막 탭을 닫으면 앞에 나온 통화가 없다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);

      fixture.tabs.close(101);

      expect(fixture.tabs.getState()).toStrictEqual({ tabs: [], activeId: null });
    });

    it('닫은 탭은 통화 내용이 바뀌거나, 다시 연결되거나, 통화가 끝나도 되살아나지 않는다', async () => {
      const fixture = await running(serverResponses.live.data);
      fixture.tabs.close(101);

      await ring(fixture, { ...RING_101, type: 'CALL_UPDATED' });
      // 다시 연결되면 아직 울리고 있는 101 의 카드가 다시 온다.
      fixture.stomp.drop();
      await vi.advanceTimersByTimeAsync(1000);

      expect(tabs(fixture)).toStrictEqual(['live 102 *']);

      await ring(fixture, serverMessages.callEnded);

      expect(tabs(fixture)).toStrictEqual(['live 102 *']);
    });

    it('닫은 통화가 내 자리에서 다시 울리면 다시 열린다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);
      fixture.tabs.close(101);

      await ring(fixture, serverMessages.callPassed);

      expect(tabs(fixture)).toStrictEqual([]);

      await ring(fixture, RING_101);

      expect(tabs(fixture)).toStrictEqual(['live 101 *']);
    });
  });

  describe('지난 통화', () => {
    it('목록에서 고르면 탭으로 열리고, 통화를 받아 오면 채워진다', async () => {
      const fixture = await running();
      let answer: (response: Response) => void = () => undefined;
      fixture.server.on(
        'GET',
        DETAIL,
        async () =>
          new Promise<Response>((resolve) => {
            answer = resolve;
          }),
      );

      fixture.tabs.open(101, summary(101));
      await settle();

      expect(tabs(fixture)).toStrictEqual(['past 101 *']);
      expect(fixture.tabs.getState().tabs[0]).toMatchObject({
        summary: { regionName: '광주' },
        detail: null,
        failed: false,
      });

      answer(json(200, serverResponses.callDetail));
      await settle();

      expect(fixture.tabs.getState().tabs[0]).toMatchObject({
        detail: { callId: 101, sameCallerCount: 3 },
        failed: false,
      });
    });

    it('이미 열려 있는 통화를 또 고르면 탭이 늘지 않고 그 탭이 앞으로 나온다', async () => {
      const fixture = await running();
      fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
      fixture.tabs.open(101, summary(101));
      await ring(fixture, RING_104);
      const opened = fixture.tabs.getState().tabs[0];

      fixture.tabs.open(101, summary(101));
      await settle();

      expect(tabs(fixture)).toStrictEqual(['past 101 *', 'live 104']);
      // 탭은 상세를 다시 받지 않는다. 앞으로 나온 통화의 메모를 서버의 것으로 맞추느라 한 번 더 물을 뿐이다.
      expect(fixture.tabs.getState().tabs[0]).toBe(opened);
      expect(fixture.server.count('GET', DETAIL)).toBe(2);
    });

    it('받아 오지 못하면 그렇게 표시하고, 다시 받을 수 있다', async () => {
      const fixture = await running();
      fixture.server.on('GET', DETAIL, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      fixture.tabs.open(101, summary(101));
      await settle();

      expect(fixture.tabs.getState().tabs[0]).toMatchObject({ detail: null, failed: true });

      fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
      fixture.tabs.reload(101);

      expect(fixture.tabs.getState().tabs[0]).toMatchObject({ detail: null, failed: false });

      await settle();

      expect(fixture.tabs.getState().tabs[0]).toMatchObject({ detail: { callId: 101 } });
    });

    it('받아 오는 사이 닫은 통화는 되살아나지 않는다', async () => {
      const fixture = await running();
      fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));

      fixture.tabs.open(101, summary(101));
      fixture.tabs.close(101);
      await settle();

      expect(tabs(fixture)).toStrictEqual([]);
    });

    it('내 자리에서 울린 통화를 닫았다가 목록에서 다시 고르면 울림 카드로 열린다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, serverMessages.callEnded);
      fixture.tabs.close(101);

      fixture.tabs.open(101, summary(101));
      await settle();

      expect(tabs(fixture)).toStrictEqual(['live 101 *']);
    });
  });

  describe('탭 사이를 오가기', () => {
    it('고른 탭이 앞으로 나온다. 없는 탭은 고를 수 없다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, RING_104);

      fixture.tabs.select(101);
      fixture.tabs.select(999);

      expect(tabs(fixture)).toStrictEqual(['live 101 *', 'live 104']);
    });

    it('다음 · 이전 탭으로 넘긴다. 끝에서는 처음으로 돈다', async () => {
      const fixture = await running(serverResponses.live.data);
      await ring(fixture, RING_104);

      fixture.tabs.step(1);

      expect(tabs(fixture)).toStrictEqual(['live 101 *', 'live 102', 'live 104']);

      fixture.tabs.step(-1);
      fixture.tabs.step(-1);

      expect(tabs(fixture)).toStrictEqual(['live 101', 'live 102 *', 'live 104']);
    });
  });

  describe('다른 탭 닫기', () => {
    it('고른 탭만 남기고 닫는다. 남긴 탭이 앞으로 나온다', async () => {
      const fixture = await running();
      fixture.server.on('GET', '/v1/desk/calls/103', () =>
        json(200, serverResponses.callDetailBare),
      );
      await ring(fixture, RING_101, RING_104);
      fixture.tabs.open(103);
      await settle();

      fixture.tabs.closeOthers(101);

      expect(tabs(fixture)).toStrictEqual(['live 101 *']);
    });

    it('그렇게 닫은 울림 카드도 다시 연결됐을 때 되살아나지 않는다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, RING_104);
      fixture.tabs.closeOthers(104);

      fixture.server.on('GET', LIVE, () =>
        success({ ...QUIET, myCards: [RING_101.payload, RING_104.payload] }),
      );
      fixture.stomp.drop();
      await vi.advanceTimersByTimeAsync(1000);

      expect(tabs(fixture)).toStrictEqual(['live 104 *']);
    });

    it('열려 있지 않은 통화를 대면 아무것도 닫지 않는다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, RING_104);

      fixture.tabs.closeOthers(999);

      expect(tabs(fixture)).toStrictEqual(['live 101', 'live 104 *']);
    });
  });

  describe('지난 통화를 고친 뒤', () => {
    it('서버가 준 새 상세로 바꾼다', async () => {
      const fixture = await running();
      fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
      fixture.tabs.open(101);
      await settle();

      fixture.tabs.replaceDetail(detail(101, { brandName: '나브랜드' }));

      expect(fixture.tabs.getState().tabs[0]).toMatchObject({
        kind: 'past',
        detail: { brandName: '나브랜드' },
      });
    });

    it('열려 있지 않은 통화나 울림 카드의 탭은 건드리지 않는다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);
      const before = fixture.tabs.getState();

      fixture.tabs.replaceDetail(detail(101));
      fixture.tabs.replaceDetail(detail(999));

      expect(fixture.tabs.getState()).toBe(before);
    });
  });

  describe('로그아웃', () => {
    it('열어 둔 탭과 닫아 둔 표시를 모두 비운다 — 다음 사람에게 넘어가지 않는다', async () => {
      const fixture = await running();
      fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
      fixture.server.on('POST', '/v1/auth/staff/login', () => json(200, serverResponses.login));
      await ring(fixture, RING_101, RING_104);
      fixture.tabs.close(104);
      fixture.tabs.open(103, null);

      await fixture.auth.logout();

      expect(fixture.tabs.getState()).toStrictEqual({ tabs: [], activeId: null });

      // 다음 사람 자리에서 같은 통화(104)가 울리고 있다.
      fixture.server.on('GET', LIVE, () =>
        success({ ...QUIET, myCards: [serverMessages.callRingBare.payload] }),
      );
      await fixture.auth.login({ loginId: 'agent02', password: 'password1' });
      await settle();

      expect(tabs(fixture)).toStrictEqual(['live 104 *']);
    });
  });
});

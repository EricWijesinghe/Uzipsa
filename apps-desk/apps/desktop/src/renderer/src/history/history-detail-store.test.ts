import { failure, serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CALLS, pageOf, TWO_CALLS } from '../desk/test-desk';
import { detail } from '../live/test-live';
import { LIVE_CALLS } from '../live/test-live-store';

import {
  ANSWERED_DETAIL,
  DETAIL_101,
  DETAIL_103,
  found,
  holdAnswers,
  isHistoryRequest,
  setUpHistoryDetail,
  watchHistoryDetail,
} from './test-history';

import type { HistoryDetailFixture, WatchedHistoryDetail } from './test-history';

const [, MISSED] = TWO_CALLS;
// 받은 사람을 박상담으로 고친 뒤 서버가 주는 101 의 상세.
const FIXED = {
  ...ANSWERED_DETAIL,
  answeredByUserId: '00000000-0000-7000-8000-000000000003',
  answeredByName: '박상담',
  answeredBySource: 'MANUAL',
};

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

async function watching(snapshot?: unknown): Promise<WatchedHistoryDetail> {
  return watchHistoryDetail(settle, snapshot);
}

// 101 을 골라 상세까지 받은 앱.
async function selected(snapshot?: unknown): Promise<WatchedHistoryDetail> {
  const fixture = await watching(snapshot);
  fixture.detail.select(101);
  await settle();
  return fixture;
}

// 수신 기록이 물으면 이 통화들로 답한다.
function listWith(fixture: HistoryDetailFixture, calls: readonly unknown[]): void {
  fixture.server.on('GET', CALLS, (request) =>
    isHistoryRequest(request) ? success(found(calls)) : success(pageOf([])),
  );
}

function row(fixture: HistoryDetailFixture, callId: number): unknown {
  return fixture.history.getState().calls.find((call) => call.callId === callId);
}

describe('수신 기록 — 고른 통화', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('고르기', () => {
    it('고르면 그 통화의 상세를 받아 온다. 받는 동안에는 상세가 비어 있다', async () => {
      const fixture = await watching();

      expect(fixture.detail.getState()).toStrictEqual({
        callId: null,
        detail: null,
        failed: false,
      });

      fixture.detail.select(101);

      expect(fixture.detail.getState()).toStrictEqual({ callId: 101, detail: null, failed: false });

      await settle();

      expect(fixture.detail.getState()).toMatchObject({
        callId: 101,
        detail: { callId: 101, sameCallerCount: 3 },
        failed: false,
      });
      expect(fixture.server.count('GET', DETAIL_101)).toBe(1);
    });

    it('같은 통화를 다시 고르면 다시 받지 않는다', async () => {
      const fixture = await selected();

      fixture.detail.select(101);
      await settle();

      expect(fixture.server.count('GET', DETAIL_101)).toBe(1);
      expect(fixture.detail.getState().detail?.callId).toBe(101);
    });

    it('받는 사이에 다른 통화를 고르면 앞의 답은 버린다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', DETAIL_101, held.responder);
      fixture.detail.select(101);
      await settle();

      fixture.detail.select(103);
      await settle();
      held.answer(success(ANSWERED_DETAIL));
      await settle();

      expect(fixture.detail.getState()).toMatchObject({ callId: 103, detail: { callId: 103 } });
    });

    it('닫으면 비운다. 받던 답도 버린다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', DETAIL_101, held.responder);
      fixture.detail.select(101);
      await settle();

      fixture.detail.close();
      held.answer(success(ANSWERED_DETAIL));
      await settle();

      expect(fixture.detail.getState()).toStrictEqual({
        callId: null,
        detail: null,
        failed: false,
      });
    });
  });

  describe('받지 못했을 때', () => {
    it('못 받았다고 알리고, 다시 받으면 상세가 온다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', DETAIL_101, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      fixture.detail.select(101);
      await settle();

      expect(fixture.detail.getState()).toStrictEqual({ callId: 101, detail: null, failed: true });

      fixture.server.on('GET', DETAIL_101, () => success(ANSWERED_DETAIL));
      fixture.detail.reload();

      expect(fixture.detail.getState()).toStrictEqual({ callId: 101, detail: null, failed: false });

      await settle();

      expect(fixture.detail.getState()).toMatchObject({ detail: { callId: 101 }, failed: false });
    });
  });

  describe('화면을 드나들 때', () => {
    it('화면이 떠 있지 않으면 받지 않고, 뜨면 받는다', async () => {
      const fixture = setUpHistoryDetail();
      await fixture.auth.start();
      await settle();

      fixture.detail.select(101);
      await settle();

      expect(fixture.server.count('GET', DETAIL_101)).toBe(0);

      fixture.detail.watch();
      await settle();

      expect(fixture.detail.getState().detail?.callId).toBe(101);
    });

    it('떠났다 와도 고른 통화가 남고, 들어올 때 다시 받는다 — 받는 동안에는 앞의 상세를 보인다', async () => {
      const fixture = await selected();
      fixture.leave();
      fixture.server.on('GET', DETAIL_101, () => success(FIXED));

      fixture.detail.watch();

      expect(fixture.detail.getState().detail?.answeredByName).toBe('김상담');

      await settle();

      expect(fixture.detail.getState().detail?.answeredByName).toBe('박상담');
      expect(fixture.server.count('GET', DETAIL_101)).toBe(2);
    });

    it('들어올 때 다시 받지 못해도 앞의 상세를 그대로 둔다', async () => {
      const fixture = await selected();
      fixture.leave();
      fixture.server.on('GET', DETAIL_101, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      fixture.detail.watch();
      await settle();

      expect(fixture.detail.getState()).toMatchObject({ detail: { callId: 101 }, failed: false });
    });

    it('떠난 뒤에 온 답은 버린다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', DETAIL_101, held.responder);
      fixture.detail.select(101);
      await settle();

      fixture.leave();
      held.answer(success(ANSWERED_DETAIL));
      await settle();

      expect(fixture.detail.getState()).toStrictEqual({ callId: 101, detail: null, failed: false });
    });
  });

  describe('목록이 바뀔 때', () => {
    it('거름을 바꿔 새로 받은 목록에 고른 통화가 없으면 닫는다', async () => {
      const fixture = await selected();
      listWith(fixture, [MISSED]);

      fixture.history.setFilters({ status: 'MISSED' });

      // 새 목록이 오기 전에는 닫지 않는다.
      expect(fixture.detail.getState().callId).toBe(101);

      await settle();

      expect(fixture.detail.getState()).toStrictEqual({
        callId: null,
        detail: null,
        failed: false,
      });
    });

    it('날짜나 쪽을 바꿔도 같다. 새 목록에 고른 통화가 있으면 그대로 둔다', async () => {
      const fixture = await selected();

      fixture.history.setFilters({ status: 'ANSWERED' });
      await settle();

      expect(fixture.detail.getState().detail?.callId).toBe(101);

      listWith(fixture, [MISSED]);
      fixture.history.setRange({ from: '2026-11-05', to: '2026-11-05' });
      await settle();

      expect(fixture.detail.getState().callId).toBeNull();
    });

    it('통화가 끝나 저절로 다시 받은 목록에 고른 통화가 없어도 닫지 않는다', async () => {
      const fixture = await selected(serverResponses.live.data);
      listWith(fixture, [MISSED]);

      fixture.stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, payload: { callId: 101 } });
      await vi.advanceTimersByTimeAsync(300);

      expect(fixture.history.getState().calls.map((call) => call.callId)).toStrictEqual([103]);
      expect(fixture.detail.getState().detail?.callId).toBe(101);
    });

    it('로그아웃하면 닫는다 — 다음 사람이 앞사람이 보던 통화를 보지 않는다', async () => {
      const fixture = await selected();
      fixture.server.on('POST', '/v1/auth/logout', () => success());

      await fixture.auth.logout();

      expect(fixture.detail.getState()).toStrictEqual({
        callId: null,
        detail: null,
        failed: false,
      });
    });
  });

  describe('고친 뒤', () => {
    it('서버가 준 새 상세로 바꾸고, 목록의 그 줄에도 옮긴다. 목록을 다시 받지는 않는다', async () => {
      const fixture = await selected();
      const asked = fixture.server.count('GET', CALLS);

      fixture.detail.replace(detail(101));
      await settle();

      expect(fixture.detail.getState().detail?.answeredByName).toBe('박상담');
      expect(row(fixture, 101)).toMatchObject({
        answeredByUserId: '00000000-0000-7000-8000-000000000003',
        answeredByName: '박상담',
      });
      expect(row(fixture, 103)).toStrictEqual(fixture.history.getState().calls[1]);
      expect(fixture.server.count('GET', CALLS)).toBe(asked);
    });

    it('보고 있지 않은 통화를 고친 것이면 목록의 그 줄만 바꾼다', async () => {
      const fixture = await selected();

      fixture.detail.replace(detail(103, { brandId: 1, brandName: '가브랜드' }));

      expect(fixture.detail.getState().detail?.callId).toBe(101);
      expect(row(fixture, 103)).toMatchObject({ brandId: 1, brandName: '가브랜드' });
    });

    it('받아 오던 상세가 고친 것보다 늦게 와도 덮지 않는다', async () => {
      const fixture = await selected();
      fixture.leave();
      const held = holdAnswers();
      fixture.server.on('GET', DETAIL_101, held.responder);
      fixture.detail.watch();
      await settle();

      fixture.detail.replace(detail(101));
      held.answer(success(ANSWERED_DETAIL));
      await settle();

      expect(fixture.detail.getState().detail?.answeredByName).toBe('박상담');
    });
  });

  it('바뀔 때마다 듣는 쪽에 알린다', async () => {
    const fixture = await watching();
    let changes = 0;
    fixture.detail.subscribe(() => {
      changes += 1;
    });

    fixture.detail.select(101);
    await settle();
    fixture.detail.select(101);
    fixture.detail.close();
    fixture.detail.close();

    // 고름 · 상세 도착 · 닫음.
    expect(changes).toBe(3);
    expect(fixture.server.count('GET', DETAIL_103)).toBe(0);
  });
});

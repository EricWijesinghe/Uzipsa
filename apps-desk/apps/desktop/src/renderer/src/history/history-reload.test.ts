import { failure, serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CALLS, TWO_CALLS } from '../desk/test-desk';
import { LIVE, LIVE_CALLS, QUIET } from '../live/test-live-store';

import { NO_FILTERS } from './history-conditions';
import { found, historyRequests, holdAnswers, setUpHistory } from './test-history';

import type { HistoryFixture } from './test-history';

const [ANSWERED, MISSED] = TWO_CALLS;

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

interface Watching extends HistoryFixture {
  readonly leave: () => void;
}

// 김상담이 로그인해 있고 수신 기록 화면이 떠 있는 앱. 첫 목록까지 받았다.
async function watching(snapshot?: unknown): Promise<Watching> {
  const fixture = setUpHistory(snapshot);
  await fixture.auth.start();
  await settle();
  const leave = fixture.history.watch();
  await settle();
  return { ...fixture, leave };
}

function callIds(fixture: HistoryFixture): number[] {
  return fixture.history.getState().calls.map((call) => call.callId);
}

function endCall(fixture: HistoryFixture, callId: number): void {
  fixture.stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, payload: { callId } });
}

describe('수신 기록 저장소 — 다시 받기', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('받는 동안', () => {
    it('처음 받는 동안은 loading 이고, 조건을 바꿔 받는 동안에는 앞의 목록을 보인다', async () => {
      const fixture = setUpHistory();
      const held = holdAnswers();
      fixture.server.on('GET', CALLS, held.responder);
      await fixture.auth.start();
      fixture.history.watch();
      await settle();

      expect(fixture.history.getState().status).toBe('loading');

      held.answer(success(found(TWO_CALLS)));
      await settle();
      fixture.history.setFilters({ status: 'MISSED' });
      await settle();

      expect(fixture.history.getState().status).toBe('ready');
      expect(callIds(fixture)).toStrictEqual([101, 103]);

      held.answer(success(found([MISSED])));
      await settle();

      expect(callIds(fixture)).toStrictEqual([103]);
    });

    it('늦게 온 앞 조건의 답은 버린다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', CALLS, held.responder);
      fixture.history.setFilters({ status: 'MISSED' });
      await settle();
      fixture.history.setFilters({ status: 'ANSWERED' });
      await settle();

      // 부재중의 답이 받음의 답보다 늦게 온다.
      held.answer(success(found([MISSED])));
      await settle();

      expect(callIds(fixture)).toStrictEqual([101, 103]);

      held.answer(success(found([ANSWERED])));
      await settle();

      expect(callIds(fixture)).toStrictEqual([101]);
    });
  });

  describe('실패', () => {
    it('받지 못하면 failed 이고, 다시 불러오기를 하면 다시 받는다', async () => {
      const fixture = setUpHistory();
      fixture.server.on('GET', CALLS, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await fixture.auth.start();
      fixture.history.watch();
      await settle();

      expect(fixture.history.getState().status).toBe('failed');

      // 가만히 두면 다시 묻지 않는다.
      await vi.advanceTimersByTimeAsync(60_000);

      expect(historyRequests(fixture.server)).toHaveLength(1);

      fixture.server.on('GET', CALLS, () => success(found(TWO_CALLS)));
      fixture.history.reload();
      await settle();

      expect(fixture.history.getState().status).toBe('ready');
      expect(callIds(fixture)).toStrictEqual([101, 103]);
    });

    it('받아 둔 목록이 있어도 지금 조건으로 못 받았으면 failed 이고, 조건을 바꾸면 다시 받아 본다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', CALLS, (request) =>
        request.query.get('status') === 'MISSED'
          ? failure(503, 'INTERNAL_SERVER_ERROR')
          : success(found(TWO_CALLS)),
      );

      fixture.history.setFilters({ status: 'MISSED' });
      await settle();

      expect(fixture.history.getState().status).toBe('failed');

      fixture.history.setFilters({ status: null });
      await settle();

      expect(fixture.history.getState().status).toBe('ready');
    });

    it('지난 날을 보다 못 받았어도, 끊겼던 연결이 다시 붙으면 받아 본다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', CALLS, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      fixture.history.setRange({ from: '2026-11-05', to: '2026-11-05' });
      await settle();

      expect(fixture.history.getState().status).toBe('failed');

      fixture.server.on('GET', CALLS, () => success(found(TWO_CALLS)));
      fixture.stomp.drop();
      await vi.advanceTimersByTimeAsync(1000 + 300);

      expect(fixture.history.getState().status).toBe('ready');
    });
  });

  describe('통화가 끝날 때', () => {
    it('오늘이 기간에 들어 있으면 다시 받는다. 잇달아 끝나도 한 번만 받는다', async () => {
      const fixture = await watching(serverResponses.live.data);
      fixture.history.setRange({ from: '2026-11-04', to: '2026-11-10' });
      await settle();
      const asked = historyRequests(fixture.server).length;

      endCall(fixture, 101);
      endCall(fixture, 103);
      await vi.advanceTimersByTimeAsync(299);

      expect(historyRequests(fixture.server)).toHaveLength(asked);

      await vi.advanceTimersByTimeAsync(1);

      expect(historyRequests(fixture.server)).toHaveLength(asked + 1);
      // 받아 오는 동안에도 앞의 목록이 보인다.
      expect(fixture.history.getState().status).toBe('ready');
    });

    it('지난 날만 보고 있으면 다시 받지 않는다', async () => {
      const fixture = await watching(serverResponses.live.data);
      fixture.history.setRange({ from: '2026-11-04', to: '2026-11-09' });
      await settle();
      const asked = historyRequests(fixture.server).length;

      endCall(fixture, 101);
      await vi.advanceTimersByTimeAsync(1000);

      expect(historyRequests(fixture.server)).toHaveLength(asked);
    });

    it('목록에 새 통화가 들어오는 것만으로는 다시 받지 않는다', async () => {
      const fixture = await watching();

      fixture.stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
      await vi.advanceTimersByTimeAsync(1000);

      expect(historyRequests(fixture.server)).toHaveLength(1);
    });

    it('끊겼다 다시 연결되면 다시 받는다', async () => {
      const fixture = await watching();

      fixture.stomp.drop();
      await vi.advanceTimersByTimeAsync(1000 + 300);

      expect(historyRequests(fixture.server)).toHaveLength(2);
    });

    it('받아 오는 중에 통화가 끝나면 그 답은 버리고 다시 받는다', async () => {
      const fixture = await watching(serverResponses.live.data);
      const held = holdAnswers();
      fixture.server.on('GET', CALLS, held.responder);
      fixture.server.on('GET', LIVE, () => success(QUIET));
      fixture.history.reload();
      await settle();

      endCall(fixture, 101);
      await vi.advanceTimersByTimeAsync(300);
      // 통화가 끝나기 전에 물었던 답: 아직 울리는 중이라고 적혀 있다.
      held.answer(success(found([MISSED])));
      await settle();

      expect(callIds(fixture)).toStrictEqual([101, 103]);

      held.answer(success(found([ANSWERED])));
      await settle();

      expect(callIds(fixture)).toStrictEqual([101]);
    });
  });

  describe('화면을 드나들 때', () => {
    it('다시 들어오면 앞의 목록을 보이면서 다시 받는다', async () => {
      const fixture = await watching();
      fixture.leave();
      fixture.server.on('GET', CALLS, () => success(found([ANSWERED])));

      fixture.history.watch();

      expect(fixture.history.getState().status).toBe('ready');
      expect(callIds(fixture)).toStrictEqual([101, 103]);

      await settle();

      expect(callIds(fixture)).toStrictEqual([101]);
    });

    it('떠나면 기다리던 것도, 통화가 끝난 것도 받지 않는다', async () => {
      // 자정 1분 전이다. 날이 바뀌는 것까지 지나 본다 — 하루를 통째로 흘리면 연결 유지 신호를 그만큼 다 돌려야 해서 느리다.
      vi.setSystemTime(new Date('2026-11-10T23:59:00+09:00'));
      const fixture = await watching({
        ...serverResponses.live.data,
        serverTime: '2026-11-10T23:59:00',
      });
      fixture.history.setFilters({ query: '56' });

      fixture.leave();
      endCall(fixture, 101);
      await vi.advanceTimersByTimeAsync(2 * 60_000);

      expect(historyRequests(fixture.server)).toHaveLength(1);
      // 고른 조건은 남아 있다.
      expect(fixture.history.getState().filters.query).toBe('56');
    });

    it('떠난 뒤에 온 답은 버린다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', CALLS, held.responder);
      fixture.history.setFilters({ status: 'MISSED' });
      await settle();

      fixture.leave();
      held.answer(success(found([MISSED])));
      await settle();

      expect(callIds(fixture)).toStrictEqual([101, 103]);
    });
  });

  describe('로그아웃', () => {
    it('조건과 목록을 비운다 — 다음 사람이 앞사람이 보던 것을 보지 않는다', async () => {
      const fixture = await watching();
      fixture.history.setRange({ from: '2026-11-04', to: '2026-11-09' });
      fixture.history.setFilters({ status: 'MISSED', mine: true });
      await settle();

      await fixture.auth.logout();
      await settle();

      expect(fixture.history.getState()).toMatchObject({
        range: { from: '2026-11-10', to: '2026-11-10' },
        filters: NO_FILTERS,
        page: 0,
        status: 'loading',
        calls: [],
        total: 0,
      });
    });
  });

  it('바뀔 때만 듣는 쪽에 알린다', async () => {
    const fixture = await watching(serverResponses.live.data);
    let changes = 0;
    fixture.history.subscribe(() => {
      changes += 1;
    });

    fixture.history.setFilters({ status: null });
    fixture.stomp.send(LIVE_CALLS, serverMessages.liveUpsert);
    await settle();

    expect(changes).toBe(0);

    endCall(fixture, 101);
    await vi.advanceTimersByTimeAsync(300);

    expect(changes).toBe(1);
  });
});

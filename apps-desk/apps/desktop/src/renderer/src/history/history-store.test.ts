import { failure, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CALLS, TWO_CALLS } from '../desk/test-desk';
import { LIVE, QUIET, REFRESH } from '../live/test-live-store';

import { NO_FILTERS } from './history-conditions';
import { found, historyRequests, holdAnswers, setUpHistory } from './test-history';

import type { HistoryFilters } from './history-conditions';
import type { HistoryFixture } from './test-history';

const TODAY = { from: '2026-11-10', to: '2026-11-10' };

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있고 수신 기록 화면이 떠 있는 앱. 첫 목록까지 받았다.
async function watching(snapshot?: unknown): Promise<HistoryFixture> {
  const fixture = setUpHistory(snapshot);
  await fixture.auth.start();
  await settle();
  fixture.history.watch();
  await settle();
  return fixture;
}

function callIds(fixture: HistoryFixture): number[] {
  return fixture.history.getState().calls.map((call) => call.callId);
}

function lastRequest(fixture: HistoryFixture): Record<string, string> | undefined {
  return historyRequests(fixture.server).at(-1);
}

describe('수신 기록 저장소', () => {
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
    it('화면이 뜨기 전에는 받지 않고, 뜨면 오늘 하루의 첫 쪽을 50건 받는다', async () => {
      const fixture = setUpHistory();
      await fixture.auth.start();
      await settle();

      expect(historyRequests(fixture.server)).toHaveLength(0);
      expect(fixture.history.getState()).toStrictEqual({
        range: TODAY,
        filters: NO_FILTERS,
        page: 0,
        status: 'loading',
        calls: [],
        fresh: false,
        total: 0,
        totalPages: 0,
        today: '2026-11-10',
      });

      fixture.history.watch();
      await settle();

      expect(historyRequests(fixture.server)).toStrictEqual([{ ...TODAY, page: '0', size: '50' }]);
      expect(fixture.history.getState()).toMatchObject({
        status: 'ready',
        total: 2,
        totalPages: 1,
      });
      expect(callIds(fixture)).toStrictEqual([101, 103]);
    });

    it('로그인하지 않았으면 받지 않는다', async () => {
      const fixture = setUpHistory();
      fixture.server.on('POST', REFRESH, () => failure(401, 'REFRESH_TOKEN_INVALID'));
      await fixture.auth.start();

      fixture.history.watch();
      await settle();

      expect(historyRequests(fixture.server)).toHaveLength(0);
    });

    it('PC 시계가 서버와 다른 날을 가리키고 있었으면, 서버 시각을 알게 된 뒤 그날 것으로 다시 받는다', async () => {
      // PC 는 9일 밤이라고 알고 있지만 서버는 10일 낮이다. 서버 시각은 실시간 목록이 와야 안다.
      vi.setSystemTime(new Date('2026-11-09T23:00:00+09:00'));
      const fixture = setUpHistory();
      const held = holdAnswers();
      fixture.server.on('GET', LIVE, held.responder);
      await fixture.auth.start();
      fixture.history.watch();
      await settle();

      expect(historyRequests(fixture.server).map((query) => query['from'])).toStrictEqual([
        '2026-11-09',
      ]);

      held.answer(success(QUIET));
      await vi.advanceTimersByTimeAsync(300);

      expect(lastRequest(fixture)).toMatchObject({ from: '2026-11-10', to: '2026-11-10' });
      expect(fixture.history.getState()).toMatchObject({ range: TODAY, today: '2026-11-10' });
    });

    it('지난 날을 보고 있어도, 서버 시각을 알게 되면 오늘이 며칠인지는 고친다', async () => {
      vi.setSystemTime(new Date('2026-11-09T23:00:00+09:00'));
      const fixture = setUpHistory();
      const held = holdAnswers();
      fixture.server.on('GET', LIVE, held.responder);
      await fixture.auth.start();
      fixture.history.watch();
      fixture.history.setRange({ from: '2026-11-05', to: '2026-11-05' });
      await settle();
      const asked = historyRequests(fixture.server).length;

      expect(fixture.history.getState().today).toBe('2026-11-09');

      held.answer(success(QUIET));
      await vi.advanceTimersByTimeAsync(300);

      expect(fixture.history.getState().today).toBe('2026-11-10');
      expect(historyRequests(fixture.server)).toHaveLength(asked);
    });

    it('날짜는 PC 의 시간대가 아니라 서버 달력으로 센다', async () => {
      // 한국 시간으로는 11일 0시 30분, 세계 표준시로는 아직 10일이다.
      vi.setSystemTime(new Date('2026-11-10T15:30:00Z'));
      const fixture = await watching({ ...QUIET, serverTime: '2026-11-11T00:30:00' });

      expect(lastRequest(fixture)).toMatchObject({ from: '2026-11-11', to: '2026-11-11' });
      expect(fixture.history.getState().today).toBe('2026-11-11');
    });
  });

  describe('거름', () => {
    const cases: readonly (readonly [Partial<HistoryFilters>, Record<string, string>])[] = [
      [{ status: 'MISSED' }, { status: 'MISSED' }],
      [{ mine: true }, { mine: 'true' }],
      [{ brand: 2 }, { brandId: '2' }],
      [{ brand: 'none' }, { unbranded: 'true' }],
      [{ regionId: 'gwangju' }, { regionId: 'gwangju' }],
      [{ inflowSourceId: 5 }, { inflowSourceId: '5' }],
      [
        { answeredByUserId: '00000000-0000-7000-8000-000000000004' },
        { answeredByUserId: '00000000-0000-7000-8000-000000000004' },
      ],
      [{ query: ' 5678 ' }, { q: '5678' }],
    ];

    it.each(cases)(
      '%o 로 거르면 서버에 %o 를 붙여 묻고 첫 쪽으로 돌아간다',
      async (filters, asked) => {
        const fixture = await watching();
        fixture.server.on('GET', CALLS, () => success(found(TWO_CALLS, { total: 120 })));
        fixture.history.reload();
        await settle();
        fixture.history.setPage(1);
        await settle();

        fixture.history.setFilters(filters);
        await vi.advanceTimersByTimeAsync(200);

        expect(lastRequest(fixture)).toStrictEqual({ ...TODAY, ...asked, page: '0', size: '50' });
        expect(fixture.history.getState()).toMatchObject({ page: 0, filters });
      },
    );

    it('빈칸뿐인 글자로는 거르지 않는다', async () => {
      const fixture = await watching();

      fixture.history.setFilters({ query: '   ' });
      await vi.advanceTimersByTimeAsync(200);

      expect(historyRequests(fixture.server)).toHaveLength(1);
    });

    it('글자를 치는 동안에는 묻지 않고, 0.2초 쉬면 마지막 글자로 한 번 묻는다', async () => {
      const fixture = await watching();

      fixture.history.setFilters({ query: '5' });
      await vi.advanceTimersByTimeAsync(100);
      fixture.history.setFilters({ query: '56' });
      await vi.advanceTimersByTimeAsync(199);

      // 칸에 보이는 글자는 바로 바뀐다.
      expect(fixture.history.getState().filters.query).toBe('56');
      expect(historyRequests(fixture.server)).toHaveLength(1);

      await vi.advanceTimersByTimeAsync(1);

      expect(historyRequests(fixture.server)).toHaveLength(2);
      expect(lastRequest(fixture)).toMatchObject({ q: '56' });
    });

    it('글자를 치는 중에 앞의 답이 와도 쉬는 시간은 줄지 않는다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', CALLS, held.responder);
      fixture.history.setFilters({ status: 'MISSED' });
      await settle();

      fixture.history.setFilters({ query: '56' });
      await vi.advanceTimersByTimeAsync(100);
      held.answer(success(found([])));
      await vi.advanceTimersByTimeAsync(99);

      expect(historyRequests(fixture.server)).toHaveLength(2);

      await vi.advanceTimersByTimeAsync(1);

      expect(historyRequests(fixture.server)).toHaveLength(3);
    });

    it('거름을 다 지우면 조건 없이 다시 묻는다', async () => {
      const fixture = await watching();
      fixture.history.setFilters({ status: 'MISSED', mine: true, query: '56' });
      await vi.advanceTimersByTimeAsync(200);

      fixture.history.resetFilters();
      await settle();

      expect(lastRequest(fixture)).toStrictEqual({ ...TODAY, page: '0', size: '50' });
      expect(fixture.history.getState().filters).toStrictEqual(NO_FILTERS);
    });
  });

  describe('날짜', () => {
    it('기간을 고르면 그 기간의 첫 쪽을 받는다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', CALLS, () => success(found(TWO_CALLS, { total: 120 })));
      fixture.history.reload();
      await settle();
      fixture.history.setPage(1);
      await settle();

      fixture.history.setRange({ from: '2026-11-04', to: '2026-11-10' });
      await settle();

      expect(lastRequest(fixture)).toStrictEqual({
        from: '2026-11-04',
        to: '2026-11-10',
        page: '0',
        size: '50',
      });
      expect(fixture.history.getState().range).toStrictEqual({
        from: '2026-11-04',
        to: '2026-11-10',
      });
    });

    it('같은 날짜를 다시 고르면 묻지 않고 보던 쪽을 그대로 둔다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', CALLS, () => success(found(TWO_CALLS, { total: 120 })));
      fixture.history.setRange({ from: '2026-11-05', to: '2026-11-05' });
      await settle();
      fixture.history.setPage(1);
      await settle();
      const asked = historyRequests(fixture.server).length;

      fixture.history.setRange({ from: '2026-11-05', to: '2026-11-05' });
      await settle();

      expect(historyRequests(fixture.server)).toHaveLength(asked);
      expect(fixture.history.getState().page).toBe(1);
    });

    it('날이 바뀌면 새 날을 따라간다 — 오늘 하루를 골라 둔 것도 같다', async () => {
      vi.setSystemTime(new Date('2026-11-10T23:59:00+09:00'));
      const fixture = await watching({ ...QUIET, serverTime: '2026-11-10T23:59:00' });
      fixture.history.setRange({ from: '2026-11-09', to: '2026-11-09' });
      fixture.history.setRange(TODAY);
      await settle();

      await vi.advanceTimersByTimeAsync(60_000 + 300);

      expect(lastRequest(fixture)).toMatchObject({ from: '2026-11-11', to: '2026-11-11' });
      expect(fixture.history.getState()).toMatchObject({
        range: { from: '2026-11-11', to: '2026-11-11' },
        today: '2026-11-11',
      });
    });

    it('지난 날을 골라 뒀으면 날이 바뀌어도 그날을 본다', async () => {
      vi.setSystemTime(new Date('2026-11-10T23:59:00+09:00'));
      const fixture = await watching({ ...QUIET, serverTime: '2026-11-10T23:59:00' });
      fixture.history.setRange({ from: '2026-11-09', to: '2026-11-09' });
      await settle();
      const asked = historyRequests(fixture.server).length;

      await vi.advanceTimersByTimeAsync(60_000 + 300);

      expect(historyRequests(fixture.server)).toHaveLength(asked);
      expect(fixture.history.getState()).toMatchObject({
        range: { from: '2026-11-09', to: '2026-11-09' },
        today: '2026-11-11',
      });
    });
  });

  describe('쪽 넘기기', () => {
    it('다음 쪽을 받는다. 없는 쪽으로는 가지 않는다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', CALLS, (request) =>
        success(found(TWO_CALLS, { page: Number(request.query.get('page')), total: 120 })),
      );
      fixture.history.reload();
      await settle();

      fixture.history.setPage(1);
      await settle();

      expect(lastRequest(fixture)).toMatchObject({ page: '1' });
      expect(fixture.history.getState()).toMatchObject({ page: 1, total: 120, totalPages: 3 });

      fixture.history.setPage(7);
      await settle();

      expect(fixture.history.getState().page).toBe(2);

      fixture.history.setPage(-1);
      await settle();

      expect(fixture.history.getState().page).toBe(0);
    });
  });
});

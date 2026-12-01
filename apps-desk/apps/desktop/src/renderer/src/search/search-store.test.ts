import { success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { found } from '../history/test-history';
import { LIVE, QUIET } from '../live/test-live-store';

import { NO_SEARCH_FILTERS } from './search-conditions';
import { BY_CALLER, searchRequests, setUpSearch, TWO_GROUPS, watchSearch } from './test-search';

import type { SearchFilters } from './search-conditions';
import type { SearchFixture, WatchedSearch } from './test-search';

const [KNOWN, HIDDEN] = TWO_GROUPS;
// 오늘(2026-11-10)까지 30일.
const MONTH = { from: '2026-10-12', to: '2026-11-10' };

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

async function watching(): Promise<WatchedSearch> {
  return watchSearch(settle);
}

function lastRequest(fixture: SearchFixture): Record<string, string> | undefined {
  return searchRequests(fixture.server).at(-1);
}

function numbers(fixture: SearchFixture): (string | null)[] {
  return fixture.search.getState().groups.map((group) => group.callerNumber);
}

describe('검색 저장소', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('받기', () => {
    it('화면이 뜨기 전에는 찾지 않고, 뜨면 최근 30일에 전화한 고객의 첫 쪽을 50명 받는다', async () => {
      const fixture = setUpSearch();
      await fixture.auth.start();
      await settle();

      expect(searchRequests(fixture.server)).toHaveLength(0);
      expect(fixture.search.getState()).toStrictEqual({
        q: '',
        callerNumber: null,
        period: '30d',
        filters: NO_SEARCH_FILTERS,
        page: 0,
        status: 'loading',
        groups: [],
        total: 0,
        totalPages: 0,
        selected: null,
      });

      fixture.search.watch();
      await settle();

      expect(searchRequests(fixture.server)).toStrictEqual([{ ...MONTH, page: '0', size: '50' }]);
      expect(fixture.search.getState()).toMatchObject({ status: 'ready', total: 2, totalPages: 1 });
      expect(numbers(fixture)).toStrictEqual(['01012345678', null]);
    });

    it('로그인하지 않았으면 찾지 않는다', async () => {
      const fixture = setUpSearch();

      fixture.search.watch();
      await settle();

      expect(searchRequests(fixture.server)).toHaveLength(0);
      // 물어 보다 실패한 것이 아니라 아예 묻지 않은 것이다.
      expect(fixture.search.getState().status).toBe('loading');
    });

    it('7일은 엿새 전부터 오늘까지, 전체는 기간 없이 묻는다', async () => {
      const fixture = await watching();

      fixture.search.setPeriod('7d');
      await settle();

      expect(lastRequest(fixture)).toStrictEqual({
        from: '2026-11-04',
        to: '2026-11-10',
        page: '0',
        size: '50',
      });

      fixture.search.setPeriod('all');
      await settle();

      expect(lastRequest(fixture)).toStrictEqual({ page: '0', size: '50' });
    });

    it('오늘은 서버 달력으로 센다 — PC 시계가 다른 날을 가리켜도 서버의 날짜로 묻는다', async () => {
      // PC 는 세계 표준시로 10일 15:30, 서버(한국)는 11일 00:30 이다.
      vi.setSystemTime(new Date('2026-11-10T15:30:00Z'));
      const fixture = setUpSearch();
      fixture.server.on('GET', LIVE, () =>
        success({ ...QUIET, serverTime: '2026-11-11T00:30:00' }),
      );
      await fixture.auth.start();
      await settle();

      fixture.search.watch();
      await settle();

      expect(lastRequest(fixture)).toMatchObject({ from: '2026-10-13', to: '2026-11-11' });
    });
  });

  describe('조건', () => {
    it.each<[Partial<SearchFilters>, Record<string, string>]>([
      [{ mine: true }, { mine: 'true' }],
      [{ brand: 2 }, { brandId: '2' }],
      [{ brand: 'none' }, { unbranded: 'true' }],
      [{ regionId: 'mokpo' }, { regionId: 'mokpo' }],
      [{ inflowSourceId: 6 }, { inflowSourceId: '6' }],
      [
        { answeredByUserId: '00000000-0000-7000-8000-000000000003' },
        { answeredByUserId: '00000000-0000-7000-8000-000000000003' },
      ],
    ])('%o 로 거르면 %o 를 실어 첫 쪽부터 묻는다', async (filters, asked) => {
      const fixture = await watching();
      fixture.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS, { total: 120 })));
      fixture.search.reload();
      await settle();
      fixture.search.setPage(1);
      await settle();

      fixture.search.setFilters(filters);
      await settle();

      expect(lastRequest(fixture)).toStrictEqual({ ...MONTH, ...asked, page: '0', size: '50' });
      expect(fixture.search.getState()).toMatchObject({ page: 0, filters });
    });

    it('찾는 글자는 앞뒤 빈칸을 떼고, 번호 조건은 그대로 실어 묻는다', async () => {
      const fixture = await watching();

      fixture.search.search({ q: '  견적 ', callerNumber: '01012345678' });
      await settle();

      expect(lastRequest(fixture)).toStrictEqual({
        ...MONTH,
        q: '견적',
        callerNumber: '01012345678',
        page: '0',
        size: '50',
      });
    });

    it('쪽은 있는 범위 안에서만 넘어간다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS, { total: 120 })));
      fixture.search.reload();
      await settle();

      fixture.search.setPage(1);
      await settle();

      expect(lastRequest(fixture)).toMatchObject({ page: '1' });
      expect(fixture.search.getState()).toMatchObject({ page: 1, total: 120, totalPages: 3 });

      fixture.search.setPage(7);
      await settle();

      expect(fixture.search.getState().page).toBe(2);

      fixture.search.setPage(-1);
      await settle();

      expect(fixture.search.getState().page).toBe(0);
    });
  });

  describe('찾기와 고르기', () => {
    it('글자로 찾으면 결과가 왔을 때 첫 번호를 고른다. 결과가 오기 전에는 고르지 않는다', async () => {
      const fixture = await watching();

      fixture.search.search({ q: '5678', callerNumber: null });

      expect(fixture.search.getState()).toMatchObject({ q: '5678', selected: null });

      await settle();

      expect(fixture.search.getState().selected).toBe('01012345678');
    });

    it('번호 조건으로 찾아도 첫 번호를 고른다. 번호를 숨긴 묶음은 빈 글자로 가리킨다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', BY_CALLER, () => success(found([HIDDEN, KNOWN])));

      fixture.search.search({ q: '', callerNumber: '01012345678' });
      await settle();

      expect(fixture.search.getState().selected).toBe('');
    });

    it('찾은 것이 없으면 고르지 않는다. 찾는 글자를 비워 최근 고객으로 돌아갈 때도 고르지 않는다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', BY_CALLER, () => success(found([])));

      fixture.search.search({ q: '없는 글자', callerNumber: null });
      await settle();

      expect(fixture.search.getState()).toMatchObject({ groups: [], selected: null });

      fixture.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS)));
      fixture.search.search({ q: '', callerNumber: null });
      await settle();

      expect(fixture.search.getState()).toMatchObject({ total: 2, selected: null });
    });

    it('같은 것을 다시 찾으면 묻지 않고 보던 쪽과 고른 번호를 그대로 둔다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS, { total: 120 })));
      fixture.search.search({ q: '5678', callerNumber: null });
      await settle();
      fixture.search.setPage(1);
      await settle();
      fixture.search.select('');
      const asked = searchRequests(fixture.server).length;

      fixture.search.search({ q: '5678', callerNumber: null });
      await settle();

      expect(searchRequests(fixture.server)).toHaveLength(asked);
      expect(fixture.search.getState()).toMatchObject({ page: 1, selected: '' });
    });

    it('빈칸만 다른 글자로 다시 찾으면 묻지 않고 바로 첫 번호를 고른다', async () => {
      const fixture = await watching();
      fixture.search.search({ q: '5678', callerNumber: null });
      await settle();
      fixture.search.select('');
      const asked = searchRequests(fixture.server).length;

      fixture.search.search({ q: '5678 ', callerNumber: null });

      expect(fixture.search.getState().selected).toBe('01012345678');
      expect(searchRequests(fixture.server)).toHaveLength(asked);
    });

    it('번호 조건만 바꾸면 첫 쪽부터 다시 묻되 고른 번호는 그대로 둔다', async () => {
      const fixture = await watching();
      fixture.search.select('');

      fixture.search.setCallerNumber('01012345678');
      await settle();

      expect(lastRequest(fixture)).toMatchObject({ callerNumber: '01012345678', page: '0' });
      expect(fixture.search.getState().selected).toBe('');

      fixture.search.setCallerNumber(null);
      await settle();

      expect(lastRequest(fixture)).toStrictEqual({ ...MONTH, page: '0', size: '50' });
    });

    it('조건을 바꿔 새로 받은 결과에 고른 번호가 없으면 닫는다. 새 결과가 오기 전에는 그대로다', async () => {
      const fixture = await watching();
      fixture.search.select('01012345678');
      fixture.server.on('GET', BY_CALLER, () => success(found([HIDDEN])));

      fixture.search.setFilters({ mine: true });

      expect(fixture.search.getState().selected).toBe('01012345678');

      await settle();

      expect(fixture.search.getState().selected).toBeNull();
    });

    it('고르고 닫는다. 결과에 없는 것은 고를 수 없다', async () => {
      const fixture = await watching();

      fixture.search.select('');

      expect(fixture.search.getState().selected).toBe('');

      fixture.search.select('01099990000');

      expect(fixture.search.getState().selected).toBeNull();

      fixture.search.select('01012345678');
      fixture.search.select(null);

      expect(fixture.search.getState().selected).toBeNull();
    });
  });
});

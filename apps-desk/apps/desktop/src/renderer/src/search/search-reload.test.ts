import { failure, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MEMO_SAVE_DELAY_MS } from '../desk/memo-store';
import { found, holdAnswers } from '../history/test-history';

import { NO_SEARCH_FILTERS } from './search-conditions';
import {
  BY_CALLER,
  KNOWN_CALL,
  searchRequests,
  setUpSearch,
  TWO_GROUPS,
  watchSearch,
} from './test-search';

import type { SearchFixture, WatchedSearch } from './test-search';

const [KNOWN, HIDDEN] = TWO_GROUPS;

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

async function watching(): Promise<WatchedSearch> {
  return watchSearch(settle);
}

function numbers(fixture: SearchFixture): (string | null)[] {
  return fixture.search.getState().groups.map((group) => group.callerNumber);
}

describe('검색 저장소 — 다시 받기', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('받는 동안과 받지 못했을 때', () => {
    it('처음 받는 동안은 loading 이고, 조건을 바꿔 받는 동안에는 앞의 결과를 보인다', async () => {
      const fixture = setUpSearch();
      const held = holdAnswers();
      fixture.server.on('GET', BY_CALLER, held.responder);
      await fixture.auth.start();
      fixture.search.watch();
      await settle();

      expect(fixture.search.getState().status).toBe('loading');

      held.answer(success(found(TWO_GROUPS)));
      await settle();
      fixture.search.setPeriod('7d');
      await settle();

      expect(fixture.search.getState().status).toBe('ready');
      expect(numbers(fixture)).toStrictEqual(['01012345678', null]);

      held.answer(success(found([HIDDEN])));
      await settle();

      expect(numbers(fixture)).toStrictEqual([null]);
    });

    it('받는 사이에 조건을 바꾸면 앞의 답은 버린다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', BY_CALLER, held.responder);
      fixture.search.setPeriod('7d');
      await settle();

      fixture.search.setPeriod('all');
      await settle();
      held.answer(success(found([HIDDEN])));
      await settle();

      expect(numbers(fixture)).toStrictEqual(['01012345678', null]);

      held.answer(success(found([KNOWN])));
      await settle();

      expect(numbers(fixture)).toStrictEqual(['01012345678']);
    });

    it('받지 못하면 failed 이고, 다시 불러오면 받는다. 조건을 바꿔도 다시 받아 본다', async () => {
      const fixture = await watching();
      fixture.server.on('GET', BY_CALLER, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      fixture.search.setPeriod('7d');
      await settle();

      expect(fixture.search.getState().status).toBe('failed');

      const asked = searchRequests(fixture.server).length;
      fixture.search.select(null);
      await settle();

      // 같은 조건을 스스로 다시 묻지는 않는다.
      expect(searchRequests(fixture.server)).toHaveLength(asked);

      fixture.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS)));
      fixture.search.reload();
      await settle();

      expect(fixture.search.getState().status).toBe('ready');
    });
  });

  describe('화면을 드나들 때', () => {
    it('다시 들어오면 앞의 결과와 고른 번호를 보이면서 다시 받는다', async () => {
      const fixture = await watching();
      fixture.search.select('01012345678');
      fixture.leave();
      fixture.server.on('GET', BY_CALLER, () => success(found([KNOWN])));

      fixture.search.watch();

      expect(fixture.search.getState()).toMatchObject({ status: 'ready', selected: '01012345678' });
      expect(numbers(fixture)).toStrictEqual(['01012345678', null]);

      await settle();

      expect(numbers(fixture)).toStrictEqual(['01012345678']);
      expect(fixture.search.getState().selected).toBe('01012345678');
    });

    it('떠나 있는 동안에는 조건을 바꿔도 찾지 않고, 떠난 뒤에 온 답은 버린다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', BY_CALLER, held.responder);
      fixture.search.setPeriod('7d');
      await settle();
      const asked = searchRequests(fixture.server).length;

      fixture.leave();
      held.answer(success(found([HIDDEN])));
      fixture.search.setPeriod('all');
      await settle();

      expect(numbers(fixture)).toStrictEqual(['01012345678', null]);
      expect(searchRequests(fixture.server)).toHaveLength(asked);
    });

    it('로그아웃하면 찾던 것과 결과를 비운다 — 다음 사람이 앞사람이 찾던 것을 보지 않는다', async () => {
      const fixture = await watching();
      fixture.server.on('POST', '/v1/auth/logout', () => success());
      fixture.search.search({ q: '5678', callerNumber: '01012345678' });
      fixture.search.setPeriod('all');
      fixture.search.setFilters({ mine: true });
      await settle();

      await fixture.auth.logout();

      expect(fixture.search.getState()).toMatchObject({
        q: '',
        callerNumber: null,
        period: '30d',
        filters: NO_SEARCH_FILTERS,
        status: 'loading',
        groups: [],
        total: 0,
        selected: null,
      });
    });
  });

  describe('메모', () => {
    it('결과에 있는 통화의 메모가 저장되면 그 통화에 옮겨 적는다. 다시 찾지는 않는다', async () => {
      const fixture = await watching();
      fixture.server.on('PUT', '/v1/desk/calls/101/memo', () =>
        success({
          content: '40평으로 다시 안내',
          updatedByUserId: '00000000-0000-7000-8000-000000000002',
          updatedByName: '김상담',
          updatedAt: '2026-11-10T14:06:00',
        }),
      );
      fixture.memos.keep(101, '32평 견적 안내');
      const [, other] = fixture.search.getState().groups;

      fixture.memos.edit(101, '40평으로 다시 안내');
      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

      expect(fixture.search.getState().groups[0]?.calls[0]?.memo).toBe('40평으로 다시 안내');
      // 다른 묶음은 그대로다.
      expect(fixture.search.getState().groups[1]).toBe(other);
      expect(searchRequests(fixture.server)).toHaveLength(1);
    });

    it('같은 번호의 다른 통화의 메모는 건드리지 않는다', async () => {
      const fixture = await watching();
      const calls = [
        { ...KNOWN_CALL, callId: 105, memo: '어제 메모' },
        { ...KNOWN_CALL, callId: 101, memo: '32평 견적 안내' },
      ];
      fixture.server.on('GET', BY_CALLER, () => success(found([{ ...KNOWN, calls }])));
      fixture.search.reload();
      await settle();

      fixture.search.patchMemo(101, '고친 메모');

      expect(fixture.search.getState().groups[0]?.calls.map((call) => call.memo)).toStrictEqual([
        '어제 메모',
        '고친 메모',
      ]);
    });

    it('메모를 바로 바꿔 적을 수 있다. 같은 글이거나 결과에 없는 통화면 알리지 않는다', async () => {
      const fixture = await watching();
      let changes = 0;
      fixture.search.subscribe(() => {
        changes += 1;
      });

      fixture.search.patchMemo(101, null);

      expect(fixture.search.getState().groups[0]?.calls[0]?.memo).toBeNull();
      expect(changes).toBe(1);

      fixture.search.patchMemo(101, null);
      fixture.search.patchMemo(999, '없는 통화');

      expect(changes).toBe(1);
    });
  });

  it('바뀔 때만 듣는 쪽에 알린다', async () => {
    const fixture = await watching();
    let changes = 0;
    fixture.search.subscribe(() => {
      changes += 1;
    });

    fixture.search.setPeriod('30d');
    fixture.search.setFilters({ mine: false });
    fixture.search.select(null);
    await settle();

    expect(changes).toBe(0);

    fixture.search.select('');

    expect(changes).toBe(1);
  });
});

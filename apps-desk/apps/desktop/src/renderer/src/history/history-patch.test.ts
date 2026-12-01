import { serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { CALLS, TWO_CALLS } from '../desk/test-desk';
import { LIVE_CALLS } from '../live/test-live-store';

import { found, historyRequests, holdAnswers, setUpHistory } from './test-history';

import type { HistoryFixture } from './test-history';

const [ANSWERED] = TWO_CALLS;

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

describe('수신 기록 저장소 — 줄 고치기', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('그 줄의 고친 칸만 바꾸고 알린다. 목록을 다시 받지는 않는다', async () => {
    const fixture = await watching();
    const [first, second] = fixture.history.getState().calls;
    let changes = 0;
    fixture.history.subscribe(() => {
      changes += 1;
    });

    fixture.history.patchCall(101, { memo: '40평으로 다시 안내', brandName: '나브랜드' });
    await settle();

    expect(changes).toBe(1);
    expect(fixture.history.getState().calls).toStrictEqual([
      { ...first, memo: '40평으로 다시 안내', brandName: '나브랜드' },
      second,
    ]);
    expect(historyRequests(fixture.server)).toHaveLength(1);
  });

  it('목록에 없는 통화면 아무 일도 없다', async () => {
    const fixture = await watching();
    const before = fixture.history.getState();
    let changes = 0;
    fixture.history.subscribe(() => {
      changes += 1;
    });

    fixture.history.patchCall(999, { memo: '없는 통화' });

    expect(changes).toBe(0);
    expect(fixture.history.getState()).toBe(before);
  });

  it('고친 줄은 다음에 다시 받을 때 서버의 것으로 돌아간다', async () => {
    const fixture = await watching();
    fixture.history.patchCall(101, { memo: '아직 서버에 없는 글' });

    fixture.history.reload();
    await settle();

    expect(fixture.history.getState().calls[0]?.memo).toBe('32평 견적 안내');
  });

  describe('쥔 목록이 지금 조건의 것인지', () => {
    it('처음 받기 전에는 아니고, 받으면 그렇다', async () => {
      const fixture = setUpHistory();
      await fixture.auth.start();
      fixture.history.watch();

      expect(fixture.history.getState().fresh).toBe(false);

      await settle();

      expect(fixture.history.getState().fresh).toBe(true);
    });

    it('조건을 바꿔 다시 받는 동안에는 아니다 — 보이는 것은 앞 조건의 목록이다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', CALLS, held.responder);

      fixture.history.setFilters({ status: 'ANSWERED' });
      await settle();

      expect(fixture.history.getState()).toMatchObject({ fresh: false, status: 'ready' });
      expect(fixture.history.getState().calls).toHaveLength(2);

      held.answer(success(found([ANSWERED])));
      await settle();

      expect(fixture.history.getState().fresh).toBe(true);
      expect(fixture.history.getState().calls).toHaveLength(1);
    });

    it('조건을 되돌리면 받지 않고도 다시 지금 조건의 것이다', async () => {
      const fixture = await watching();
      const held = holdAnswers();
      fixture.server.on('GET', CALLS, held.responder);
      fixture.history.setFilters({ query: '56' });

      expect(fixture.history.getState().fresh).toBe(false);

      fixture.history.setFilters({ query: '' });

      expect(fixture.history.getState().fresh).toBe(true);
    });

    it('통화가 끝나 같은 조건으로 다시 받는 동안에는 그대로다', async () => {
      const fixture = await watching(serverResponses.live.data);
      const seen: boolean[] = [];
      fixture.history.subscribe(() => {
        seen.push(fixture.history.getState().fresh);
      });

      fixture.stomp.send(LIVE_CALLS, { ...serverMessages.liveRemove, payload: { callId: 101 } });
      await vi.advanceTimersByTimeAsync(300);

      expect(seen).toStrictEqual([true]);
      expect(historyRequests(fixture.server)).toHaveLength(2);
    });

    it('로그아웃하면 아니다', async () => {
      const fixture = await watching();
      fixture.server.on('POST', '/v1/auth/logout', () => success());

      await fixture.auth.logout();

      expect(fixture.history.getState().fresh).toBe(false);
    });
  });
});

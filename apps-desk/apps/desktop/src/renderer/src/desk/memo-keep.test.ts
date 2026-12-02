import { json, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { T } from '../live/test-live';

import { MEMO_SAVE_DELAY_MS } from './memo-store';
import { setUpDesk } from './test-desk';

import type { DeskFixture } from './test-desk';
import type { CallMemo } from '@desk/api';

const DETAIL = '/v1/desk/calls/101';
const MEMO = '/v1/desk/calls/101/memo';
// 상세에 실려 온 101 의 메모.
const KNOWN: CallMemo = {
  content: '32평 견적 안내',
  updatedByUserId: '00000000-0000-7000-8000-000000000002',
  updatedByName: '김상담',
  updatedAt: T,
};
// 저장하면 서버가 돌려주는 메모.
const SAVED = { ...serverResponses.callDetail.data.memo, content: '예약 확정' };

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있는 앱. 메모를 저장하면 "예약 확정"으로 저장됐다고 답한다.
async function running(): Promise<DeskFixture> {
  const fixture = setUpDesk();
  fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
  fixture.server.on('PUT', MEMO, () => success(SAVED));
  await fixture.auth.start();
  await settle();
  return fixture;
}

describe('메모 — 탭이 아닌 자리에서 보는 통화', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('쥐라고 하면 넘겨준 메모로 쥐고 듣는 쪽에 알린다. 탭으로 열지 않아도 쓸 수 있다', async () => {
    const fixture = await running();
    let changes = 0;
    fixture.memos.subscribe(() => {
      changes += 1;
    });

    fixture.memos.keep(101, KNOWN);

    expect(changes).toBe(1);
    expect(fixture.memos.get(101)).toMatchObject({ text: '32평 견적 안내', status: 'saved' });

    fixture.memos.edit(101, '예약 확정');
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    expect(fixture.server.count('PUT', MEMO)).toBe(1);
    expect(fixture.memos.get(101)).toMatchObject({ text: '예약 확정', status: 'saved' });
  });

  it('메모가 없는 통화는 빈 칸으로 쥔다. 서버에 다시 묻지 않는다', async () => {
    const fixture = await running();

    fixture.memos.keep(101, null);
    await settle();

    expect(fixture.memos.get(101)).toMatchObject({ text: '', status: 'idle' });
    expect(fixture.server.count('GET', DETAIL)).toBe(0);
  });

  it('글만 아는 메모(목록의 한 줄)로 쥐면 그 글로 시작하고 저장 상태는 비어 있다. 고치면 저장한다', async () => {
    const fixture = await running();

    fixture.memos.keep(101, '32평 견적 안내');
    await settle();

    expect(fixture.memos.get(101)).toStrictEqual({
      text: '32평 견적 안내',
      status: 'idle',
      savedAt: null,
      savedBy: null,
    });
    // 글을 이미 아니까 서버에 다시 묻지 않는다.
    expect(fixture.server.count('GET', DETAIL)).toBe(0);

    fixture.memos.edit(101, '32평 견적 안내');
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    // 같은 글이면 보내지 않는다.
    expect(fixture.server.count('PUT', MEMO)).toBe(0);

    fixture.memos.edit(101, '예약 확정');
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    expect(fixture.server.count('PUT', MEMO)).toBe(1);
    expect(fixture.memos.get(101)).toMatchObject({ text: '예약 확정', status: 'saved' });
  });

  it('놓으면 저장이 끝난 메모를 놓는다. 두 번 놓아도 한 번만 센다', async () => {
    const fixture = await running();
    const release = fixture.memos.keep(101, KNOWN);
    const releaseOther = fixture.memos.keep(101, KNOWN);

    release();
    release();

    // 다른 자리에서 아직 보고 있다.
    expect(fixture.memos.get(101).text).toBe('32평 견적 안내');

    releaseOther();

    expect(fixture.memos.get(101).text).toBe('');
  });

  it('저장이 끝나지 않은 글은 놓으라고 해도 저장될 때까지 쥔다', async () => {
    const fixture = await running();
    const release = fixture.memos.keep(101, KNOWN);
    fixture.memos.edit(101, '예약 확정');

    release();

    expect(fixture.memos.get(101).text).toBe('예약 확정');

    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    expect(fixture.server.count('PUT', MEMO)).toBe(1);
    expect(fixture.memos.get(101).text).toBe('');
  });

  it('같은 통화가 탭으로도 열려 있으면 같은 글을 쥔다. 한쪽이 놓아도 다른 쪽이 보는 동안 남는다', async () => {
    const fixture = await running();
    fixture.tabs.open(101);
    await settle();
    fixture.memos.edit(101, '예약 확정');
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    // 탭에서 쓴 글이 이미 있으면 넘겨준 옛 메모로 덮지 않는다.
    const release = fixture.memos.keep(101, KNOWN);

    expect(fixture.memos.get(101).text).toBe('예약 확정');

    fixture.tabs.close(101);

    expect(fixture.memos.get(101).text).toBe('예약 확정');

    release();

    expect(fixture.memos.get(101).text).toBe('');
  });

  it('로그아웃하면 쥐고 있던 것도 비운다. 그 뒤에 놓아도 탈이 없다', async () => {
    const fixture = await running();
    fixture.server.on('POST', '/v1/auth/logout', () => success());
    const release = fixture.memos.keep(101, KNOWN);

    await fixture.auth.logout();
    release();

    expect(fixture.memos.get(101).text).toBe('');
  });

  describe('저장을 알릴 때', () => {
    it('저장될 때마다 통화 번호와 서버가 준 메모로 알린다. 그만 듣겠다고 하면 알리지 않는다', async () => {
      const fixture = await running();
      const saved: unknown[] = [];
      const stop = fixture.memos.onSaved((callId, memo) => {
        saved.push([callId, memo?.content ?? null]);
      });
      fixture.memos.keep(101, KNOWN);

      fixture.memos.edit(101, '예약 확정');
      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

      expect(saved).toStrictEqual([[101, '예약 확정']]);

      // 다 지우면 서버는 메모가 없다고 답한다.
      fixture.server.on('PUT', MEMO, () => success());
      fixture.memos.edit(101, '');
      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

      expect(saved).toStrictEqual([
        [101, '예약 확정'],
        [101, null],
      ]);

      stop();
      fixture.server.on('PUT', MEMO, () => success(SAVED));
      fixture.memos.edit(101, '예약 확정');
      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

      expect(saved).toHaveLength(2);
    });
  });
});

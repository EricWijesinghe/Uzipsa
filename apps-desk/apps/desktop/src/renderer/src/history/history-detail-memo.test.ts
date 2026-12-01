import { failure, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MEMO_SAVE_DELAY_MS } from '../desk/memo-store';

import { ANSWERED_DETAIL, DETAIL_101, watchHistoryDetail } from './test-history';

import type { HistoryDetailFixture, WatchedHistoryDetail } from './test-history';

const MEMO_101 = '/v1/desk/calls/101/memo';

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 수신 기록에서 101 을 골라 상세까지 받은 앱.
async function selected(): Promise<WatchedHistoryDetail> {
  const fixture = await watchHistoryDetail(settle);
  fixture.detail.select(101);
  await settle();
  return fixture;
}

function row(fixture: HistoryDetailFixture, callId: number): unknown {
  return fixture.history.getState().calls.find((call) => call.callId === callId);
}

describe('수신 기록 — 고른 통화의 메모', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('고른 통화의 메모를 쥐고, 닫으면 놓는다', async () => {
    const fixture = await selected();

    expect(fixture.memos.get(101)).toMatchObject({ text: '32평 견적 안내', status: 'saved' });

    fixture.detail.close();

    expect(fixture.memos.get(101)).toMatchObject({ text: '', status: 'idle' });
  });

  it('메모가 저장되면 목록의 그 줄에 옮긴다. 다 지우면 그 줄의 메모도 비운다', async () => {
    const fixture = await selected();
    fixture.server.on('PUT', MEMO_101, () =>
      success({ ...ANSWERED_DETAIL.memo, content: '40평으로 다시 안내' }),
    );

    fixture.memos.edit(101, '40평으로 다시 안내');
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    expect(row(fixture, 101)).toMatchObject({ memo: '40평으로 다시 안내' });

    fixture.server.on('PUT', MEMO_101, () => success());
    fixture.memos.edit(101, '');
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    expect(row(fixture, 101)).toMatchObject({ memo: null });
  });

  it('쓰던 글은 닫아도 저장한다', async () => {
    const fixture = await selected();
    fixture.server.on('PUT', MEMO_101, () =>
      success({ ...ANSWERED_DETAIL.memo, content: '쓰다가 닫음' }),
    );

    fixture.memos.edit(101, '쓰다가 닫음');
    fixture.detail.close();
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    expect(fixture.server.count('PUT', MEMO_101)).toBe(1);
    expect(row(fixture, 101)).toMatchObject({ memo: '쓰다가 닫음' });
  });

  it('들어올 때 다시 받은 상세의 메모가 달라졌으면(다른 상담사가 고쳤으면) 그 메모로 바꾼다', async () => {
    const fixture = await selected();
    fixture.leave();
    fixture.server.on('GET', DETAIL_101, () =>
      success({
        ...ANSWERED_DETAIL,
        memo: {
          ...ANSWERED_DETAIL.memo,
          content: '박상담이 고친 메모',
          updatedByUserId: '00000000-0000-7000-8000-000000000003',
        },
      }),
    );

    fixture.detail.watch();
    await settle();

    expect(fixture.memos.get(101).text).toBe('박상담이 고친 메모');
  });

  it('쓰는 중이면 다시 받은 메모로 덮지 않는다', async () => {
    const fixture = await selected();
    fixture.server.on('PUT', MEMO_101, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    fixture.memos.edit(101, '쓰는 중');
    fixture.leave();
    fixture.server.on('GET', DETAIL_101, () =>
      success({ ...ANSWERED_DETAIL, memo: { ...ANSWERED_DETAIL.memo, content: '서버의 메모' } }),
    );

    fixture.detail.watch();
    await settle();

    expect(fixture.memos.get(101).text).toBe('쓰는 중');
  });
});

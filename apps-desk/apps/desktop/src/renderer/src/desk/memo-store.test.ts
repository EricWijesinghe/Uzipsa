import { failure, json, serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { MEMO_MAX_LENGTH, MEMO_RETRY_MS, MEMO_SAVE_DELAY_MS } from './memo-store';
import { setUpDesk } from './test-desk';

import type { DeskFixture } from './test-desk';
import type { Responder } from '@desk/api/testing';

const DETAIL = '/v1/desk/calls/101';
const MEMO = '/v1/desk/calls/101/memo';
// 견본의 지난 통화 101 에는 김상담이 쓴 메모가 있다.
const EXISTING = '32평 견적 안내';

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

function contentOf(body: unknown): string {
  return typeof body === 'object' &&
    body !== null &&
    'content' in body &&
    typeof body.content === 'string'
    ? body.content
    : '';
}

// 서버가 저장하고 돌려주는 메모. 김상담이 14:06 에 쓴 것으로 답한다.
const stored: Responder = (request) =>
  success({
    content: contentOf(request.body),
    updatedByUserId: '00000000-0000-7000-8000-000000000002',
    updatedByName: '김상담',
    updatedAt: '2026-11-10T14:06:00',
  });

// 김상담이 로그인해 있는 앱. 메모 저장은 받아 준다.
async function running(): Promise<DeskFixture> {
  const fixture = setUpDesk();
  fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
  fixture.server.on('PUT', MEMO, stored);
  await fixture.auth.start();
  await settle();
  return fixture;
}

// 지난 통화 101 을 탭으로 연 앱.
async function withPastTab(): Promise<DeskFixture> {
  const fixture = await running();
  fixture.tabs.open(101);
  await settle();
  return fixture;
}

function saves(fixture: DeskFixture): string[] {
  return fixture.server.requests
    .filter((request) => request.method === 'PUT' && request.path === MEMO)
    .map((request) => contentOf(request.body));
}

async function write(fixture: DeskFixture, text: string): Promise<void> {
  fixture.memos.edit(101, text);
  await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);
}

// 답을 붙잡아 두었다가 테스트가 풀어 주는 응답.
function held(answer: Responder): { readonly responder: Responder; readonly release: () => void } {
  let release = (): void => undefined;
  const waiting = new Promise<void>((resolve) => {
    release = resolve;
  });
  return {
    responder: async (request) => {
      await waiting;
      return answer(request);
    },
    release: () => {
      release();
    },
  };
}

describe('메모', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('열 때', () => {
    it('지난 통화를 열면 상세에 실려 온 메모와 저장한 사람 · 때를 쥔다', async () => {
      const fixture = await withPastTab();

      expect(fixture.memos.get(101)).toStrictEqual({
        text: EXISTING,
        status: 'saved',
        savedAt: new Date('2026-11-10T14:05:07.123+09:00'),
        savedBy: { userId: '00000000-0000-7000-8000-000000000002', name: '김상담' },
      });
    });

    it('메모가 없는 통화와 열지 않은 통화는 빈 칸이다', async () => {
      const fixture = await running();
      fixture.server.on('GET', '/v1/desk/calls/103', () =>
        json(200, serverResponses.callDetailBare),
      );

      fixture.tabs.open(103);
      await settle();

      const empty = { text: '', status: 'idle', savedAt: null, savedBy: null };

      expect(fixture.memos.get(103)).toStrictEqual(empty);
      expect(fixture.memos.get(999)).toStrictEqual(empty);
    });

    it('울림 카드에는 메모가 실려 오지 않아서 서버에서 받아 온다', async () => {
      const fixture = await running();

      fixture.stomp.send(MY_CALLS, serverMessages.callRing);
      await settle();

      expect(fixture.server.count('GET', DETAIL)).toBe(1);
      expect(fixture.memos.get(101)).toMatchObject({ text: EXISTING, status: 'saved' });
    });

    it('받아 오기 전에 쓰기 시작했으면 쓴 글을 그대로 둔다', async () => {
      const fixture = await running();
      const detail = held(() => json(200, serverResponses.callDetail));
      fixture.server.on('GET', DETAIL, detail.responder);
      fixture.stomp.send(MY_CALLS, serverMessages.callRing);
      await settle();

      fixture.memos.edit(101, '방금 쓴 글');
      detail.release();
      await settle();

      expect(fixture.memos.get(101).text).toBe('방금 쓴 글');
    });

    it('서버에 닿지 못해 못 받았으면 조금 뒤에 다시 받는다', async () => {
      const fixture = await running();
      fixture.server.on('GET', DETAIL, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      fixture.stomp.send(MY_CALLS, serverMessages.callRing);
      await settle();

      expect(fixture.memos.get(101).text).toBe('');

      fixture.server.on('GET', DETAIL, () => json(200, serverResponses.callDetail));
      await vi.advanceTimersByTimeAsync(MEMO_RETRY_MS);

      expect(fixture.memos.get(101).text).toBe(EXISTING);
    });
  });

  describe('저장', () => {
    it('입력을 쉬면 저장한다. 그때까지는 "저장 중"이다', async () => {
      const fixture = await withPastTab();

      fixture.memos.edit(101, '32평 견적 안내, 24일 오전 희망');

      expect(fixture.memos.get(101)).toMatchObject({ status: 'saving' });

      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS - 1);

      expect(saves(fixture)).toStrictEqual([]);

      await vi.advanceTimersByTimeAsync(1);

      expect(saves(fixture)).toStrictEqual(['32평 견적 안내, 24일 오전 희망']);
      expect(fixture.memos.get(101)).toStrictEqual({
        text: '32평 견적 안내, 24일 오전 희망',
        status: 'saved',
        savedAt: new Date('2026-11-10T14:06:00+09:00'),
        savedBy: { userId: '00000000-0000-7000-8000-000000000002', name: '김상담' },
      });
    });

    it('입력 칸을 떠나면 쉼을 기다리지 않고 바로 저장한다', async () => {
      const fixture = await withPastTab();

      fixture.memos.edit(101, '오후 방문 희망');
      fixture.memos.flush(101);
      await vi.advanceTimersByTimeAsync(0);

      expect(saves(fixture)).toStrictEqual(['오후 방문 희망']);

      fixture.memos.flush(101);
      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

      expect(saves(fixture)).toStrictEqual(['오후 방문 희망']);
    });

    it('연달아 쓰는 동안에는 보내지 않고, 쉬었을 때의 글만 보낸다', async () => {
      const fixture = await withPastTab();

      fixture.memos.edit(101, '예');
      await vi.advanceTimersByTimeAsync(200);
      fixture.memos.edit(101, '예약');
      await vi.advanceTimersByTimeAsync(200);
      fixture.memos.edit(101, '예약 확정');
      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

      expect(saves(fixture)).toStrictEqual(['예약 확정']);
    });

    it('보내는 사이에 더 쓰면 답이 온 뒤에 이어서 저장한다 — 요청을 겹쳐 보내지 않는다', async () => {
      const fixture = await withPastTab();
      const first = held(stored);
      fixture.server.on('PUT', MEMO, first.responder);
      await write(fixture, '처음 글');
      fixture.server.on('PUT', MEMO, stored);

      await write(fixture, '처음 글에 덧붙임');

      expect(saves(fixture)).toStrictEqual(['처음 글']);
      expect(fixture.memos.get(101).status).toBe('saving');

      first.release();
      await settle();

      expect(saves(fixture)).toStrictEqual(['처음 글', '처음 글에 덧붙임']);
      expect(fixture.memos.get(101)).toMatchObject({ text: '처음 글에 덧붙임', status: 'saved' });
    });

    it('다 지우면 서버의 메모도 지워진다', async () => {
      const fixture = await withPastTab();
      fixture.server.on('PUT', MEMO, () => success());

      await write(fixture, '');

      expect(saves(fixture)).toStrictEqual(['']);
      expect(fixture.memos.get(101)).toMatchObject({ text: '', status: 'saved', savedBy: null });
    });

    it('고쳤다가 저장된 글로 되돌리면 보내지 않는다', async () => {
      const fixture = await withPastTab();

      fixture.memos.edit(101, `${EXISTING}!`);
      await write(fixture, EXISTING);

      expect(saves(fixture)).toStrictEqual([]);
      expect(fixture.memos.get(101).status).toBe('saved');
    });

    it('서버가 받는 길이보다 긴 글은 받지 않는다', async () => {
      const fixture = await withPastTab();

      await write(fixture, '가'.repeat(MEMO_MAX_LENGTH + 1));

      expect(fixture.memos.get(101).text).toBe(EXISTING);
      expect(saves(fixture)).toStrictEqual([]);
    });
  });

  describe('저장하지 못했을 때', () => {
    it('쓴 글을 쥔 채 알리고, 5초마다 스스로 다시 저장한다', async () => {
      const fixture = await withPastTab();
      fixture.server.on('PUT', MEMO, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      await write(fixture, '예약 확정');

      expect(fixture.memos.get(101)).toMatchObject({ text: '예약 확정', status: 'failed' });

      await vi.advanceTimersByTimeAsync(MEMO_RETRY_MS);

      expect(saves(fixture)).toStrictEqual(['예약 확정', '예약 확정']);
      expect(fixture.memos.get(101).status).toBe('failed');

      fixture.server.on('PUT', MEMO, stored);
      await vi.advanceTimersByTimeAsync(MEMO_RETRY_MS);

      expect(fixture.memos.get(101)).toMatchObject({ text: '예약 확정', status: 'saved' });
    });

    it('서버가 내용을 거절한 것은 다시 보내지 않는다. 고치면 다시 보낸다', async () => {
      const fixture = await withPastTab();
      fixture.server.on('PUT', MEMO, () => failure(400, 'INVALID_INPUT_VALUE'));

      await write(fixture, '예약 확정');
      await vi.advanceTimersByTimeAsync(10 * MEMO_RETRY_MS);

      expect(saves(fixture)).toStrictEqual(['예약 확정']);
      expect(fixture.memos.get(101).status).toBe('failed');

      fixture.server.on('PUT', MEMO, stored);
      await write(fixture, '예약 확정함');

      expect(fixture.memos.get(101)).toMatchObject({ text: '예약 확정함', status: 'saved' });
    });

    it('탭을 닫아도 저장될 때까지 놓지 않는다', async () => {
      const fixture = await withPastTab();
      fixture.server.on('PUT', MEMO, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await write(fixture, '예약 확정');

      fixture.tabs.close(101);

      expect(fixture.memos.get(101)).toMatchObject({ text: '예약 확정', status: 'failed' });

      fixture.server.on('PUT', MEMO, stored);
      await vi.advanceTimersByTimeAsync(MEMO_RETRY_MS);

      expect(saves(fixture)).toStrictEqual(['예약 확정', '예약 확정']);
      // 저장됐으니 놓는다. 다시 열면 서버의 것을 새로 받는다.
      expect(fixture.memos.get(101).text).toBe('');
    });
  });

  describe('놓을 때', () => {
    it('입력을 쉬기 전에 탭을 닫아도 쓴 글은 저장한다', async () => {
      const fixture = await withPastTab();
      fixture.memos.edit(101, '예약 확정');

      fixture.tabs.close(101);
      await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

      expect(saves(fixture)).toStrictEqual(['예약 확정']);
    });

    it('닫았다 다시 열면 서버의 메모를 새로 받는다', async () => {
      const fixture = await withPastTab();
      fixture.tabs.close(101);
      const changed = {
        ...serverResponses.callDetail.data,
        memo: { ...serverResponses.callDetail.data.memo, content: '다른 상담사가 고친 글' },
      };
      fixture.server.on('GET', DETAIL, () => success(changed));

      fixture.tabs.open(101);
      await settle();

      expect(fixture.memos.get(101).text).toBe('다른 상담사가 고친 글');
    });

    it('로그아웃하면 비운다. 저장을 기다리던 글도 다음 사람 이름으로 나가지 않는다', async () => {
      const fixture = await withPastTab();
      fixture.server.on('PUT', MEMO, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await write(fixture, '예약 확정');
      fixture.server.on('PUT', MEMO, stored);

      await fixture.auth.logout();
      await vi.advanceTimersByTimeAsync(10 * MEMO_RETRY_MS);

      expect(saves(fixture)).toStrictEqual(['예약 확정']);
      expect(fixture.memos.get(101).text).toBe('');
    });
  });

  it('바뀔 때마다 듣는 쪽에 알린다', async () => {
    const fixture = await withPastTab();
    const seen: string[] = [];
    fixture.memos.subscribe(() => {
      seen.push(fixture.memos.get(101).status);
    });

    await write(fixture, '예약 확정');

    expect(seen).toStrictEqual(['saving', 'saved']);
  });
});

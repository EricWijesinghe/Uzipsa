import { json, serverMessages, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { MEMO_SAVE_DELAY_MS } from './memo-store';
import { setUpDesk } from './test-desk';

import type { DeskFixture } from './test-desk';
import type { CallMemo } from '@desk/api';
import type { Responder } from '@desk/api/testing';

const DETAIL = '/v1/desk/calls/101';
const MEMO = '/v1/desk/calls/101/memo';
// 견본의 통화 101 에 김상담이 14:05 에 쓴 메모.
const MINE = serverResponses.callDetail.data.memo;
// 그 뒤(14:20)에 다른 자리의 박상담이 고쳐 쓴 메모. 서버가 주는 모양과, 화면이 넘겨받는 모양.
const THEIRS = {
  content: '고객이 25일로 바꿔 달라고 함',
  updatedByUserId: '00000000-0000-7000-8000-000000000003',
  updatedByName: '박상담',
  updatedAt: '2026-11-10T14:20:00',
};
const THEIRS_MEMO: CallMemo = { ...THEIRS, updatedAt: new Date('2026-11-10T14:20:00+09:00') };
const MINE_MEMO: CallMemo = { ...MINE, updatedAt: new Date('2026-11-10T14:05:07+09:00') };

interface Sync extends DeskFixture {
  // 서버에 지금 있는 메모를 바꾼다(다른 상담사가 쓴 것처럼). null 이면 지운 것이다.
  readonly onServer: (memo: unknown) => void;
  // 다음 통화 조회의 답을 붙잡아 둔다. 돌려주는 함수를 부르면 답이 간다.
  readonly holdNextLoad: () => () => void;
}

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

// 김상담이 로그인해 있고 내 자리에서 101 이 울려 탭이 열려 있는 앱. 메모는 서버의 것(김상담의 글)을 받아 왔다.
async function ringing(): Promise<Sync> {
  const fixture = setUpDesk();
  let memo: unknown = MINE;
  let gate: Promise<void> | null = null;
  const detail: Responder = async () => {
    const waiting = gate;
    gate = null;
    await waiting;
    return success({ ...serverResponses.callDetail.data, memo });
  };
  fixture.server.on('GET', DETAIL, detail);
  fixture.server.on('GET', '/v1/desk/calls/104', () => json(200, serverResponses.callDetailBare));
  // 저장하면 김상담이 14:30 에 쓴 것으로 서버에 남는다.
  fixture.server.on('PUT', MEMO, (request) => {
    memo = {
      content: contentOf(request.body),
      updatedByUserId: '00000000-0000-7000-8000-000000000002',
      updatedByName: '김상담',
      updatedAt: '2026-11-10T14:30:00',
    };
    return success(memo);
  });
  await fixture.auth.start();
  await settle();
  fixture.stomp.send(MY_CALLS, serverMessages.callRing);
  await settle();
  return {
    ...fixture,
    onServer: (next) => {
      memo = next;
    },
    holdNextLoad: () => {
      let release = (): void => undefined;
      gate = new Promise<void>((resolve) => {
        release = resolve;
      });
      return () => {
        release();
      };
    },
  };
}

function loads(fixture: DeskFixture): number {
  return fixture.server.count('GET', DETAIL);
}

// 통화 1건에 메모는 하나다. 옛 글(빈 칸)을 보인 채로 두면 거기에 쓴 글이 다른 상담사의 메모를 덮어쓴다.
describe('메모 — 열어 둔 통화를 서버의 것으로 맞추기', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('탭이 열려 있는 통화를 수신 기록에서 열면, 방금 받은 상세의 새 메모로 바로 바뀐다', async () => {
    const fixture = await ringing();
    expect(fixture.memos.get(101)).toMatchObject({ text: MINE.content });

    fixture.memos.keep(101, THEIRS_MEMO);

    expect(fixture.memos.get(101)).toMatchObject({
      text: THEIRS.content,
      status: 'saved',
      savedBy: { userId: '00000000-0000-7000-8000-000000000003', name: '박상담' },
    });
    expect(loads(fixture)).toBe(1);
  });

  it('글만 아는 자리(검색의 한 줄)에서 다른 글로 쥐면 서버에 물어서 맞춘다. 같은 글이면 묻지 않는다', async () => {
    const fixture = await ringing();

    fixture.memos.keep(101, MINE.content);
    await settle();
    expect(loads(fixture)).toBe(1);

    fixture.onServer(THEIRS);
    fixture.memos.keep(101, '목록에 남아 있던 옛 글');
    await settle();

    expect(loads(fixture)).toBe(2);
    expect(fixture.memos.get(101)).toMatchObject({
      text: THEIRS.content,
      savedBy: { name: '박상담' },
    });
  });

  it('탭이 앞으로 나오면 서버의 메모를 다시 받는다', async () => {
    const fixture = await ringing();
    fixture.stomp.send(MY_CALLS, serverMessages.callRingBare);
    await settle();
    fixture.onServer(THEIRS);

    fixture.tabs.select(101);
    await settle();

    expect(fixture.memos.get(101)).toMatchObject({ text: THEIRS.content });
  });

  it('통화가 달라지면(끝남) 서버의 메모를 다시 받는다', async () => {
    const fixture = await ringing();
    fixture.onServer(THEIRS);

    fixture.stomp.send(MY_CALLS, serverMessages.callEnded);
    await settle();

    expect(fixture.memos.get(101)).toMatchObject({ text: THEIRS.content });
  });

  it('다른 상담사가 메모를 지웠으면 빈 칸이 된다', async () => {
    const fixture = await ringing();
    fixture.onServer(null);

    fixture.stomp.send(MY_CALLS, serverMessages.callEnded);
    await settle();

    expect(fixture.memos.get(101).text).toBe('');
  });

  it('쓰는 중이면 건드리지 않는다', async () => {
    const fixture = await ringing();
    fixture.memos.edit(101, '내가 쓰는 글');

    fixture.memos.keep(101, THEIRS_MEMO);
    fixture.stomp.send(MY_CALLS, serverMessages.callEnded);
    await settle();

    expect(fixture.memos.get(101).text).toBe('내가 쓰는 글');
    expect(loads(fixture)).toBe(1);
  });

  it('서버에 물어본 사이에 쓰기 시작했으면 늦게 온 답으로 덮지 않는다', async () => {
    const fixture = await ringing();
    fixture.onServer(THEIRS);
    const answer = fixture.holdNextLoad();
    fixture.stomp.send(MY_CALLS, serverMessages.callEnded);
    await settle();

    fixture.memos.edit(101, '내가 쓰는 글');
    answer();
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    expect(fixture.memos.get(101)).toMatchObject({ text: '내가 쓰는 글', status: 'saved' });
  });

  // 지난 통화의 탭 · 목록의 줄이 쥐고 있는 메모는 내가 고치기 전의 것일 수 있다.
  it('내가 저장한 글은 뒤늦게 넘겨받은 옛 메모로 되돌아가지 않는다', async () => {
    const fixture = await ringing();
    fixture.memos.edit(101, '예약 확정');
    await vi.advanceTimersByTimeAsync(MEMO_SAVE_DELAY_MS);

    fixture.memos.keep(101, MINE_MEMO);
    await settle();

    expect(fixture.memos.get(101)).toMatchObject({ text: '예약 확정', status: 'saved' });
  });
});

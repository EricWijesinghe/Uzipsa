import { describe, expect, it } from 'vitest';

import { isPopupAction, isPopupDismissTarget, isPopupFeed, isPopupState } from './popup';

import type { PopupCard } from './popup';

const CARD: PopupCard = {
  callId: 101,
  status: 'RINGING',
  statusDetail: null,
  ringingSince: 1_794_000_000_000,
  talkingSince: null,
  pickedUp: false,
  seat: '자리 2',
  brandName: '가브랜드',
  regionName: '광주',
  district: '북구',
  inflowSourceName: '네이버',
  virtualNumber: '050712345678',
  callerNumber: '01012345678',
  previousCallCount: 1,
  lastCall: {
    startedAt: 1_793_700_000_000,
    status: 'ANSWERED',
    answeredByName: '김상담',
    memo: '32평 견적 안내',
  },
};

function feedOf(...cards: unknown[]): unknown {
  return { cards, clockOffsetMs: 0 };
}

describe('알림창에 보일 카드의 모양', () => {
  it('카드가 없는 것과 칸이 다 찬 카드를 받는다', () => {
    expect(isPopupFeed(feedOf())).toBe(true);
    expect(isPopupFeed(feedOf(CARD))).toBe(true);
  });

  it('비어 있어도 되는 칸은 null 로 받는다(모르는 050 · 번호를 숨긴 전화)', () => {
    const bare = {
      ...CARD,
      seat: null,
      brandName: null,
      regionName: null,
      district: null,
      inflowSourceName: null,
      virtualNumber: null,
      callerNumber: null,
      previousCallCount: 0,
      lastCall: null,
    };

    expect(isPopupFeed(feedOf(bare))).toBe(true);
  });

  it('통화 중인 카드와 다른 자리가 당겨받은 카드를 받는다', () => {
    const talking = { ...CARD, status: 'TALKING', talkingSince: 1_794_000_006_000, pickedUp: true };
    const taken = { ...CARD, status: 'TAKEN', statusDetail: '자리 3 · 박상담' };

    expect(isPopupFeed(feedOf(talking, taken))).toBe(true);
  });

  it.each([
    ['받은 때가 숫자가 아님', { ...CARD, talkingSince: '2026-11-10' }],
    ['받은 때가 빠짐', { ...CARD, talkingSince: undefined }],
    ['당겨받음이 참거짓이 아님', { ...CARD, pickedUp: 'yes' }],
    ['통화 번호가 숫자가 아님', { ...CARD, callId: '101' }],
    ['통화 번호가 0', { ...CARD, callId: 0 }],
    ['모르는 상태', { ...CARD, status: 'DONE' }],
    ['울리기 시작한 때가 숫자가 아님', { ...CARD, ringingSince: '2026-11-10' }],
    ['칸이 빠짐', { ...CARD, brandName: undefined }],
    ['글자 칸에 숫자', { ...CARD, regionName: 3 }],
    ['터무니없이 긴 글', { ...CARD, district: '가'.repeat(6001) }],
    ['이전 통화 수가 음수', { ...CARD, previousCallCount: -1 }],
    ['지난 통화의 모양이 다름', { ...CARD, lastCall: { startedAt: 'x' } }],
  ])('%s — 받지 않는다', (_why, card) => {
    expect(isPopupFeed(feedOf(card))).toBe(false);
  });

  it('카드 목록이 배열이 아니거나, 시계 차이가 숫자가 아니거나, 터무니없이 많으면 받지 않는다', () => {
    expect(isPopupFeed({ cards: {}, clockOffsetMs: 0 })).toBe(false);
    expect(isPopupFeed({ cards: [], clockOffsetMs: Number.NaN })).toBe(false);
    expect(isPopupFeed({ cards: Array.from({ length: 201 }, () => CARD), clockOffsetMs: 0 })).toBe(
      false,
    );
    expect(isPopupFeed(null)).toBe(false);
    expect(isPopupFeed([])).toBe(false);
  });

  it('알림창이 받는 것에는 연결 끊김 여부가 더 있어야 한다', () => {
    expect(isPopupState({ cards: [CARD], clockOffsetMs: 0, offline: true })).toBe(true);
    expect(isPopupState({ cards: [CARD], clockOffsetMs: 0 })).toBe(false);
    expect(isPopupState({ cards: [CARD], clockOffsetMs: 0, offline: 'yes' })).toBe(false);
  });
});

describe('알림창에서 한 일의 모양', () => {
  it('열기 · 닫기 · 다시 연결을 받는다', () => {
    expect(isPopupAction({ type: 'open', callId: 101 })).toBe(true);
    expect(isPopupAction({ type: 'open', callId: null })).toBe(true);
    expect(isPopupAction({ type: 'close', callId: 101 })).toBe(true);
    expect(isPopupAction({ type: 'retry' })).toBe(true);
  });

  it('모르는 일이나 통화 번호가 이상한 것은 받지 않는다', () => {
    expect(isPopupAction({ type: 'open' })).toBe(false);
    expect(isPopupAction({ type: 'close', callId: null })).toBe(false);
    expect(isPopupAction({ type: 'close', callId: 1.5 })).toBe(false);
    expect(isPopupAction({ type: 'quit' })).toBe(false);
    expect(isPopupAction('retry')).toBe(false);
  });

  it('닫을 수 있는 것은 통화 카드와 연결 끊김 한 줄이다', () => {
    expect(isPopupDismissTarget(101)).toBe(true);
    expect(isPopupDismissTarget('connection')).toBe(true);
    expect(isPopupDismissTarget('101')).toBe(false);
    expect(isPopupDismissTarget(0)).toBe(false);
  });
});

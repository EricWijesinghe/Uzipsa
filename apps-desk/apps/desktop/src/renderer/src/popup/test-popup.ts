import type { PopupCard, PopupState } from '../../../shared/popup';

// PC 시계는 09:00, 서버는 그보다 5시간 5분 앞선 14:05 다.
export const PC_NOW = new Date('2026-11-10T09:00:00+09:00');
export const SERVER_NOW = new Date('2026-11-10T14:05:00+09:00');
export const CLOCK_OFFSET = SERVER_NOW.getTime() - PC_NOW.getTime();
export const LAST_CALL_AT = new Date('2026-11-07T14:05:00+09:00');

// 6초째 울리고 있는, 전에 한 번 온 번호의 전화.
export function card(callId: number, changes: Partial<PopupCard> = {}): PopupCard {
  return {
    callId,
    status: 'RINGING',
    statusDetail: null,
    ringingSince: SERVER_NOW.getTime() - 6000,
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
      startedAt: LAST_CALL_AT.getTime(),
      status: 'ANSWERED',
      answeredByName: '김상담',
      memo: '32평 견적 안내',
    },
    ...changes,
  };
}

export function stateOf(cards: readonly PopupCard[], offline = false): PopupState {
  return { cards, clockOffsetMs: CLOCK_OFFSET, offline };
}

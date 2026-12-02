import type { CallCard, CallDetail, CallMessage, CallSummary, LiveCall } from '@desk/api';

// 테스트에서 쓰는 통화 견본. 값은 가짜다.
export const T = new Date('2026-11-10T14:05:00+09:00');

export function after(seconds: number): Date {
  return new Date(T.getTime() + seconds * 1000);
}

export function card(callId: number, changes: Partial<CallCard> = {}): CallCard {
  return {
    callId,
    status: 'RINGING',
    callerNumber: '01012345678',
    virtualNumber: '050712345678',
    brandId: 1,
    brandName: '가브랜드',
    regionId: 'gwangju',
    regionName: '광주',
    district: '북구',
    inflowSourceId: 5,
    inflowSourceName: '네이버',
    startedAt: T,
    myPhone: { id: 11, label: '자리 2', number070: '07012340002' },
    answeredByName: null,
    answeredVia: null,
    answeredAt: null,
    answeredPhone: null,
    pickedUp: false,
    today: { sameRegionCount: 4, sameInflowSourceCount: 2 },
    history: null,
    ...changes,
  };
}

export function liveCall(callId: number, changes: Partial<LiveCall> = {}): LiveCall {
  return {
    callId,
    status: 'RINGING',
    callerNumber: '01012345678',
    virtualNumber: '050712345678',
    brandName: '가브랜드',
    receivedAt: T,
    unlocatedFrom: null,
    visibleUntil: after(90),
    currentPhoneLabel: '자리 2',
    currentUserName: '김상담',
    answeredAt: null,
    pickedUp: false,
    ...changes,
  };
}

// 박상담이 받고 끝난 통화.
export function detail(callId: number, changes: Partial<CallDetail> = {}): CallDetail {
  return {
    callId,
    status: 'ANSWERED',
    callerNumber: '01012345678',
    virtualNumber: '050712345678',
    brandId: 2,
    brandName: '나브랜드',
    brandSource: 'AUTO',
    regionId: 'gwangju',
    regionName: '광주',
    district: '북구',
    inflowSourceId: 5,
    inflowSourceName: '네이버',
    startedAt: T,
    connectedAt: after(8),
    endedAt: after(60),
    inDurationSec: 60,
    outDurationSec: 52,
    closedFrom: null,
    answeredPhone: { id: 12, label: '자리 3', number070: '07012340003' },
    answeredByUserId: '00000000-0000-7000-8000-000000000003',
    answeredByName: '박상담',
    answeredBySource: 'AUTO',
    answeredVia: 'KEYPHONE',
    inboundConfirmed: true,
    programAnswered: false,
    pickedUp: false,
    rings: [],
    recordings: [],
    memo: null,
    sameCallerCount: 1,
    ...changes,
  };
}

// 오늘 목록의 한 줄: 김상담이 받고 끝난 통화.
export function summary(callId: number, changes: Partial<CallSummary> = {}): CallSummary {
  return {
    callId,
    status: 'ANSWERED',
    callerNumber: '01012345678',
    virtualNumber: '050712345678',
    brandId: 1,
    brandName: '가브랜드',
    brandSource: 'AUTO',
    regionId: 'gwangju',
    regionName: '광주',
    district: '북구',
    inflowSourceId: 5,
    inflowSourceName: '네이버',
    startedAt: T,
    connectedAt: after(8),
    endedAt: after(190),
    inDurationSec: 190,
    outDurationSec: 182,
    answeredByUserId: '00000000-0000-7000-8000-000000000002',
    answeredByName: '김상담',
    answeredVia: 'KEYPHONE',
    pickedUp: false,
    memo: null,
    ...changes,
  };
}

type CardMessageType =
  'CALL_RING' | 'CALL_PASSED' | 'CALL_ANSWERED' | 'CALL_UPDATED' | 'CALL_ENDED';

export function cardMessage(type: CardMessageType, payload: CallCard, at = T): CallMessage {
  return { type, serverTime: at, payload };
}

export function upsertMessage(payload: LiveCall, at = T): CallMessage {
  return { type: 'LIVE_UPSERT', serverTime: at, payload };
}

export function removeMessage(callId: number, at = T): CallMessage {
  return { type: 'LIVE_REMOVE', serverTime: at, payload: { callId } };
}

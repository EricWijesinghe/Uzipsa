import { serverMessages } from '@desk/api/testing';

// 통화 중 · 당겨받음 장면의 메시지. 견본에서 만든다 — 견본의 받음 알림은 김상담(나, 자리 2)이 101 을 당겨받은 것이다.
const { callAnswered, liveUpsertTalking } = serverMessages;

export const SEAT3 = { id: 12, label: '자리 3', number070: '07012340003' };
// 견본의 101 을 받은 때.
export const ANSWERED_AT = new Date('2026-11-10T14:05:06+09:00');

// 내가 당겨받았다. 내 자리에서 울린 적이 없으면 101 의 카드가 여기서 처음 온다.
export const PICKED_UP = callAnswered;
// 내 자리에서 울리던 101 을 내가 받았다.
export const ANSWERED_HERE = {
  ...callAnswered,
  payload: { ...callAnswered.payload, pickedUp: false },
};
// 내 자리에서 울리던 101 을 자리 3 의 박상담이 당겨받았다.
export const TAKEN = {
  ...callAnswered,
  type: 'CALL_UPDATED',
  payload: { ...callAnswered.payload, answeredByName: '박상담', answeredPhone: SEAT3 },
};
// 넘어간 자리 3 에서 박상담이 받았다(당겨받음이 아니다).
export const ANSWERED_THERE = { ...TAKEN, payload: { ...TAKEN.payload, pickedUp: false } };

// 실시간 목록의 101: 자리 2 에서 통화 중(견본) · 자리 3 에서 통화 중.
export const TALKING_HERE = liveUpsertTalking;
export const TALKING_THERE = {
  ...liveUpsertTalking,
  payload: {
    ...liveUpsertTalking.payload,
    currentPhoneLabel: '자리 3',
    currentUserName: '박상담',
  },
};

import { describe, expect, it } from 'vitest';

import messages from '../testing/server-messages.json';

import { CALL_MESSAGE_TYPES, parseCallMessage } from './call-message';

import type { CallMessage } from './call-message';

// server-messages.json 은 서버의 메시지 브로커가 쓰는 변환기로 실제로 찍어 낸 메시지다.
// 손으로 고치지 않는다 — 서버의 모양이 바뀌면 다시 찍는다.
function parsed(message: unknown): CallMessage {
  const result = parseCallMessage(JSON.stringify(message));
  if (result.kind !== 'message') {
    throw new Error(`읽지 못했다: ${JSON.stringify(result)}`);
  }
  return result.message;
}

describe('서버가 보낸 메시지 읽기', () => {
  it.each(Object.entries(messages))('견본 %s 를 읽는다', (_name, message) => {
    expect(parseCallMessage(JSON.stringify(message)).kind).toBe('message');
  });

  it('견본에 메시지 종류가 모두 들어 있다', () => {
    const types = new Set(Object.values(messages).map((message) => message.type));

    expect([...types].toSorted()).toStrictEqual([...CALL_MESSAGE_TYPES].toSorted());
  });

  it('서버 시각은 한국 시간으로 읽는다', () => {
    const message = parsed(messages.callRing);

    expect(message.serverTime).toStrictEqual(new Date('2026-11-10T14:05:04+09:00'));
  });

  it('울림 카드는 내 자리 키폰과 이전 통화를 싣고 온다', () => {
    const message = parsed(messages.callRing);

    expect(message).toMatchObject({
      type: 'CALL_RING',
      payload: {
        callId: 101,
        status: 'RINGING',
        myPhone: { label: '자리 2', number070: '07012340002' },
        history: { previousCallCount: 1 },
      },
    });
  });

  it('번호가 가려진 통화의 카드는 번호 · 브랜드 · 이전 통화가 비어서 온다', () => {
    const message = parsed(messages.callRingBare);

    expect(message.payload).toMatchObject({ callerNumber: null, brandName: null, history: null });
  });

  it('끝난 통화의 카드에는 결과와 받은 사람이 실린다', () => {
    expect(parsed(messages.callEnded).payload).toMatchObject({
      status: 'ANSWERED',
      answeredByName: '김상담',
      answeredVia: 'KEYPHONE',
    });
    expect(parsed(messages.callEndedMissed).payload).toMatchObject({
      status: 'MISSED',
      answeredByName: null,
    });
  });

  it('받은 사람의 카드에는 받은 때와 받은 키폰이 실린다. 당겨받았으면 그렇게 적혀 온다', () => {
    const message = parsed(messages.callAnswered);

    expect(message.type).toBe('CALL_ANSWERED');
    expect(message.payload).toMatchObject({
      status: 'RINGING',
      answeredAt: new Date('2026-11-10T14:05:06+09:00'),
      answeredPhone: { id: 11, label: '자리 2' },
      answeredByName: '김상담',
      pickedUp: true,
    });
    expect(parsed(messages.callRing).payload).toMatchObject({
      answeredAt: null,
      answeredPhone: null,
      pickedUp: false,
    });
  });

  it('통화 중인 전화는 실시간 목록에 받은 때와 받은 자리를 싣고 온다', () => {
    expect(parsed(messages.liveUpsertTalking).payload).toMatchObject({
      callId: 101,
      answeredAt: new Date('2026-11-10T14:05:06+09:00'),
      pickedUp: true,
      currentPhoneLabel: '자리 2',
      currentUserName: '김상담',
    });
    expect(parsed(messages.liveUpsert).payload).toMatchObject({
      answeredAt: null,
      pickedUp: false,
    });
  });

  it('실시간 목록 한 줄은 빠지는 시각을 싣고 온다. 울린 자리를 모르면 그렇게 볼 시각도 온다', () => {
    expect(parsed(messages.liveUpsert).payload).toMatchObject({
      callId: 101,
      unlocatedFrom: null,
      visibleUntil: new Date('2026-11-10T14:06:34+09:00'),
      currentPhoneLabel: '자리 2',
    });
    expect(parsed(messages.liveUpsertUnlocated).payload).toMatchObject({
      callId: 103,
      unlocatedFrom: new Date('2026-11-10T14:05:05+09:00'),
      currentPhoneLabel: null,
    });
  });

  it('목록에서 빼라는 메시지는 통화 번호만 온다', () => {
    expect(parsed(messages.liveRemove)).toMatchObject({
      type: 'LIVE_REMOVE',
      payload: { callId: 101 },
    });
  });
});

describe('읽을 수 없는 메시지', () => {
  it('화면이 모르는 종류는 버린다 — 서버가 새 종류를 더해도 멎지 않는다', () => {
    const body = JSON.stringify({ type: 'CALL_TRANSFERRED', serverTime: 'x', payload: {} });

    expect(parseCallMessage(body)).toStrictEqual({ kind: 'unknown' });
  });

  it.each([
    ['JSON 이 아닌 글', 'CONNECTED'],
    ['종류가 없는 것', '{"payload":{}}'],
    ['빈 글', ''],
  ])('%s 은 읽지 않는다', (_name, body) => {
    expect(parseCallMessage(body).kind).toBe('invalid');
  });

  it('아는 종류인데 모양이 다르면 어긋난 자리만 알린다. 값은 싣지 않는다', () => {
    const broken = {
      ...messages.callRing,
      payload: { ...messages.callRing.payload, status: 'HOLDING', callerNumber: 1012345678 },
    };

    const result = parseCallMessage(JSON.stringify(broken));

    expect(result).toStrictEqual({
      kind: 'invalid',
      reason: 'CALL_RING: payload.status: invalid_value, payload.callerNumber: invalid_type',
    });
  });
});

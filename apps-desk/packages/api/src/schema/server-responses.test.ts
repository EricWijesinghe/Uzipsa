import { describe, expect, it } from 'vitest';
import { z } from 'zod';

import responses from '../testing/server-responses.json';

import { tokenPairSchema } from './auth';
import {
  callDetailSchema,
  callerGroupSchema,
  callMemoSchema,
  callSummarySchema,
  liveSnapshotSchema,
  phoneSignalResultSchema,
} from './call';
import { inflowSourceSchema, quickTagSchema } from './catalog';
import { phoneLoginSchema } from './phone';
import { pageOf } from './primitives';
import { quoteSchema } from './quote';
import { bookingBoardSchema } from './stats';
import { myProfileSchema, userSummarySchema } from './user';

// server-responses.json 은 상담 데스크 서버가 찍어 낸 응답(봉투째, camelCase)에 우집사의 직원 id(UUID) · 지역 코드를 넣은 견본이다.
// 가짜 서버(testing/fake-server.ts)가 우집사의 선 모양(snake_case, 봉투 없음)으로 바꿔 답한다.
const CASES: readonly (readonly [string, z.ZodType, unknown])[] = [
  ['로그인', tokenPairSchema, responses.login.data],
  ['토큰 갱신', tokenPairSchema, responses.tokenRefresh.data],
  ['내 정보', myProfileSchema, responses.me.data],
  ['실시간 목록', liveSnapshotSchema, responses.live.data],
  ['실시간 목록(통화 중 · 당겨받음)', liveSnapshotSchema, responses.liveTalking.data],
  ['통화 상세', callDetailSchema, responses.callDetail.data],
  ['통화 상세(당겨받은 통화)', callDetailSchema, responses.callDetailPickedUp.data],
  ['키폰 알림의 결과', phoneSignalResultSchema, responses.phoneSignal.data],
  ['키폰 알림의 결과(맞는 통화 없음)', phoneSignalResultSchema, responses.phoneSignalNoMatch.data],
  ['통화 상세(빈 칸이 많은 통화)', callDetailSchema, responses.callDetailBare.data],
  ['키폰 로그인 정보', phoneLoginSchema, responses.phoneLogin.data],
  ['메모', callMemoSchema, responses.memo.data],
  ['통화내역', pageOf(callSummarySchema), responses.calls.data],
  ['고객 번호 묶음', pageOf(callerGroupSchema), responses.callsByCaller.data],
  ['견적', quoteSchema, responses.quote.data],
  ['견적(가격 정책 없음)', quoteSchema, responses.quoteUnavailable.data],
  ['상담사별 예약 수', bookingBoardSchema, responses.bookingBoard.data],
  ['상담사별 예약 수(아직 셀 수 없음)', bookingBoardSchema, responses.bookingBoardNotYet.data],
  ['상담사 목록', z.array(userSummarySchema), responses.users.data],
  ['유입 경로 목록', z.array(inflowSourceSchema), responses.inflowSources.data],
  ['빠른 태그', z.array(quickTagSchema), responses.quickTags.data],
];

describe('서버가 실제로 내는 응답', () => {
  it.each(CASES)('%s 응답이 검사를 통과한다', (_name, schema, data) => {
    expect(schema.safeParse(data).error?.issues).toBeUndefined();
  });

  it('서버 시각은 한국 시간으로 읽은 Date 가 된다', () => {
    const live = liveSnapshotSchema.parse(responses.live.data);

    expect(live.serverTime.toISOString()).toBe('2026-11-10T05:05:07.123Z');
    expect(live.live[0]?.visibleUntil.toISOString()).toBe('2026-11-10T05:06:30.000Z');
    expect(live.live[0]?.unlocatedFrom).toBeNull();
    expect(live.live[1]?.unlocatedFrom?.toISOString()).toBe('2026-11-10T05:05:05.000Z');
  });

  it('받았다고 알려 오기 전에는 받은 때가 비어 있고, 통화 중이면 받은 때 · 받은 키폰 · 당겨받음이 실린다', () => {
    const ringing = liveSnapshotSchema.parse(responses.live.data);
    const talking = liveSnapshotSchema.parse(responses.liveTalking.data);

    expect(ringing.live[0]).toMatchObject({ answeredAt: null, pickedUp: false });
    expect(ringing.myCards[0]).toMatchObject({
      answeredAt: null,
      answeredPhone: null,
      pickedUp: false,
    });
    expect(talking.live[0]?.answeredAt?.toISOString()).toBe('2026-11-10T05:05:06.000Z');
    expect(talking.live[0]?.pickedUp).toBe(true);
    expect(talking.myCards[0]?.answeredAt?.toISOString()).toBe('2026-11-10T05:05:06.000Z');
    expect(talking.myCards[0]?.answeredPhone).toStrictEqual(talking.myCards[0]?.myPhone);
    expect(talking.myCards[0]?.pickedUp).toBe(true);
  });

  it('당겨받은 통화의 상세는 받은 키폰이 울린 순서에 없다', () => {
    const detail = callDetailSchema.parse(responses.callDetailPickedUp.data);

    expect(detail).toMatchObject({
      programAnswered: true,
      pickedUp: true,
      inboundConfirmed: false,
    });
    expect(detail.rings.map((ring) => ring.phone.id)).not.toContain(detail.answeredPhone?.id);
  });

  it('녹음 기록은 파일이 있는 자리와 알린 때가 실리고, 없으면 빈 목록이다', () => {
    const recorded = callDetailSchema.parse(responses.callDetail.data);
    const bare = callDetailSchema.parse(responses.callDetailBare.data);

    expect(recorded.recordings.map((recording) => recording.phone.label)).toStrictEqual(['자리 2']);
    expect(recorded.recordings[0]?.reportedAt.toISOString()).toBe('2026-11-10T05:08:40.000Z');
    expect(bare.recordings).toStrictEqual([]);
  });

  it('카드의 빈 칸은 null 로 온다: 표시 제한 번호는 이전 통화가 없다', () => {
    const [full, bare] = liveSnapshotSchema.parse(responses.live.data).myCards;

    expect(full?.history?.recent.map((call) => call.callId)).toStrictEqual([90, 80]);
    expect(full?.myPhone).toStrictEqual({ id: 11, label: '자리 2', number070: '07012340002' });
    expect(bare).toMatchObject({
      callerNumber: null,
      brandId: null,
      myPhone: null,
      history: null,
      today: { sameRegionCount: null, sameInflowSourceCount: null },
      answeredVia: 'MOBILE',
    });
  });

  it('날짜만 있는 값은 글자 그대로 둔다', () => {
    const board = bookingBoardSchema.parse(responses.bookingBoard.data);

    expect(board.today).toBe('2026-11-10');
    expect(board.monthFrom).toBe('2026-11-01');
  });
});

describe('서버와 어긋난 응답', () => {
  const card = responses.live.data.myCards[0];

  it('모르는 상태 값이 오면 걸러 낸다', () => {
    const result = callDetailSchema.safeParse({ ...responses.callDetail.data, status: 'HELD' });

    expect(result.error?.issues[0]?.path).toStrictEqual(['status']);
  });

  it('있어야 할 칸이 빠지면 걸러 낸다', () => {
    const withoutTime = { live: responses.live.data.live, myCards: responses.live.data.myCards };

    expect(liveSnapshotSchema.safeParse(withoutTime).error?.issues[0]?.path).toStrictEqual([
      'serverTime',
    ]);
  });

  it('비면 안 되는 칸이 null 이면 걸러 낸다', () => {
    const result = liveSnapshotSchema.safeParse({
      ...responses.live.data,
      myCards: [{ ...card, startedAt: null }],
    });

    expect(result.error?.issues[0]?.path).toStrictEqual(['myCards', 0, 'startedAt']);
  });

  it('숫자여야 할 칸에 글자가 오거나 시각 모양이 다르면 걸러 낸다', () => {
    const result = liveSnapshotSchema.safeParse({
      ...responses.live.data,
      myCards: [{ ...card, callId: '101', startedAt: '2026-11-10 14:05:00' }],
    });

    expect(result.error?.issues.map((issue) => issue.path.at(-1))).toStrictEqual([
      'callId',
      'startedAt',
    ]);
  });
});

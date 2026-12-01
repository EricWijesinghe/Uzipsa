import {
  callDetailSchema,
  callerGroupSchema,
  callMemoSchema,
  callSummarySchema,
  liveSnapshotSchema,
} from '../schema/call';
import { nothing, pageOf } from '../schema/primitives';

import type { CallOptions, HttpClient } from '../http/client';
import type {
  CallDetail,
  CallerGroup,
  CallMemo,
  CallStatus,
  CallSummary,
  LiveSnapshot,
} from '../schema/call';
import type { Page } from '../schema/primitives';

// 통화내역 · 검색의 조건. 빈 조건은 거르지 않는다.
export interface CallSearchParams {
  // 숫자 · 하이픈 · 공백만으로 2자리 이상이면 번호 검색(고객 번호 · 050, 뒤 4자리로도 찾는다),
  // 아니면 글자 검색(메모 · 브랜드 · 받은 사람 · 지역 · 구)이다. 50자까지.
  readonly q?: string | undefined;
  readonly brandId?: number | undefined;
  // true 면 브랜드 미확인 통화만 본다. brandId 는 무시된다.
  readonly unbranded?: boolean | undefined;
  readonly answeredByUserId?: string | undefined;
  // true 면 내가 받은 통화만 본다. answeredByUserId 는 무시된다.
  readonly mine?: boolean | undefined;
  readonly status?: CallStatus | undefined;
  // 기간. "2026-11-10" 모양이고 두 날짜를 다 포함한다.
  readonly from?: string | undefined;
  readonly to?: string | undefined;
  // 이 번호와 정확히 같은 통화만 본다(같은 고객의 지난 통화).
  readonly callerNumber?: string | undefined;
  readonly regionId?: string | undefined;
  // 통화에 복사된 구와 정확히 같아야 한다. 부분 일치는 q 로 한다.
  readonly district?: string | undefined;
  readonly inflowSourceId?: number | undefined;
  // 0 부터. size 는 기본 50, 최대 100.
  readonly page?: number | undefined;
  readonly size?: number | undefined;
}

export interface CallRecordingReport {
  // 녹음 파일을 가진 PC 의 키폰. 내게 배정된 키폰이어야 한다(PHONE_NOT_MINE).
  readonly phoneId: number;
  // 녹취 폴더 안의 파일 이름만. 경로를 섞으면 거절된다.
  readonly fileName: string;
}

export interface CallsApi {
  readonly list: (params?: CallSearchParams, options?: CallOptions) => Promise<Page<CallSummary>>;
  // 같은 조건을 고객 번호로 묶어서 본다.
  readonly listByCaller: (
    params?: CallSearchParams,
    options?: CallOptions,
  ) => Promise<Page<CallerGroup>>;
  readonly get: (callId: number, options?: CallOptions) => Promise<CallDetail>;
  // 지금 울리는 통화와 내 자리에서 울린 카드, 서버 시각. 접속 · 재접속 때 화면을 맞추는 데 쓴다.
  readonly live: (options?: CallOptions) => Promise<LiveSnapshot>;
  // 빈 글자(공백뿐 포함)를 보내면 메모가 지워지고 null 이 온다.
  readonly writeMemo: (callId: number, content: string) => Promise<CallMemo | null>;
  readonly assignBrand: (callId: number, brandId: number) => Promise<CallDetail>;
  readonly assignAnsweredBy: (callId: number, userId: string) => Promise<CallDetail>;
  // 상담사 프로그램이 녹음 파일을 이 PC 에 저장한 뒤 알린다. 파일은 올리지 않는다. 같은 파일을 다시 알려도 된다.
  readonly reportRecording: (callId: number, recording: CallRecordingReport) => Promise<void>;
}

const callPageSchema = pageOf(callSummarySchema);
const callerGroupPageSchema = pageOf(callerGroupSchema);
// 메모를 지우면 서버는 data 없이 답한다.
const writtenMemoSchema = callMemoSchema.nullish().transform((memo) => memo ?? null);

export function createCallsApi(http: HttpClient): CallsApi {
  return {
    list: async (params, options) =>
      http.get('/v1/desk/calls', callPageSchema, { query: params, ...options }),
    listByCaller: async (params, options) =>
      http.get('/v1/desk/calls/by-caller', callerGroupPageSchema, { query: params, ...options }),
    get: async (callId, options) => http.get(`/v1/desk/calls/${callId}`, callDetailSchema, options),
    live: async (options) => http.get('/v1/desk/calls/live', liveSnapshotSchema, options),
    writeMemo: async (callId, content) =>
      http.put(`/v1/desk/calls/${callId}/memo`, writtenMemoSchema, { body: { content } }),
    assignBrand: async (callId, brandId) =>
      http.put(`/v1/desk/calls/${callId}/brand`, callDetailSchema, { body: { brandId } }),
    assignAnsweredBy: async (callId, userId) =>
      http.put(`/v1/desk/calls/${callId}/answered-by`, callDetailSchema, { body: { userId } }),
    reportRecording: async (callId, recording) =>
      http.post(`/v1/desk/calls/${callId}/recordings`, nothing, { body: recording }),
  };
}

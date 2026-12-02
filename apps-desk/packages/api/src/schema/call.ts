import { z } from 'zod';

import { integer, serverDateTime } from './primitives';

// UNKNOWN: 끝 신호 없이 오래돼 닫은 통화(결과 미확인).
export const CALL_STATUSES = ['RINGING', 'ANSWERED', 'MISSED', 'UNKNOWN'] as const;
export const callStatusSchema = z.enum(CALL_STATUSES);
export type CallStatus = z.infer<typeof callStatusSchema>;

// 브랜드 · 받은 사람을 서버가 정했는지(AUTO) 사람이 고쳤는지(MANUAL).
export const ASSIGN_SOURCES = ['AUTO', 'MANUAL'] as const;
export const assignSourceSchema = z.enum(ASSIGN_SOURCES);
export type AssignSource = z.infer<typeof assignSourceSchema>;

export const ANSWERED_VIAS = ['KEYPHONE', 'MOBILE'] as const;
export const answeredViaSchema = z.enum(ANSWERED_VIAS);
export type AnsweredVia = z.infer<typeof answeredViaSchema>;

export const phoneRefSchema = z.object({
  id: integer,
  label: z.string(),
  number070: z.string(),
});
export type PhoneRef = z.infer<typeof phoneRefSchema>;

// 울림 카드에 실리는 같은 번호의 이전 통화 한 건. 메모는 잘리지 않고 온다.
export const previousCallSchema = z.object({
  callId: integer,
  startedAt: serverDateTime,
  status: callStatusSchema,
  answeredByName: z.string().nullable(),
  brandName: z.string().nullable(),
  regionName: z.string().nullable(),
  district: z.string().nullable(),
  inflowSourceName: z.string().nullable(),
  memo: z.string().nullable(),
});
export type PreviousCall = z.infer<typeof previousCallSchema>;

// 상담사 한 명에게 보이는 울림 카드.
// callerNumber 가 null 이면 발신번호 표시 제한이고, 그때는 이전 통화를 알 수 없어 history 도 null 이다.
// myPhone 은 내 자리에서 울린 키폰이다. today 의 두 수는 지역 · 유입 경로가 비어 있으면 null 이다.
// answeredAt 은 상담사 프로그램이 받았다고 알린 때다. 값이 있고 status 가 RINGING 이면 통화 중이다.
// 그때 answeredPhone 이 myPhone 과 같으면 내가 받은 것이고, 다르면 다른 자리가 받은 것이다(pickedUp 이면 당겨받음).
// 내 자리에서 울린 적 없는 통화를 내가 받았으면 myPhone 은 받은 키폰이다.
export const callCardSchema = z.object({
  callId: integer,
  status: callStatusSchema,
  callerNumber: z.string().nullable(),
  virtualNumber: z.string().nullable(),
  brandId: integer.nullable(),
  brandName: z.string().nullable(),
  regionId: z.string().nullable(),
  regionName: z.string().nullable(),
  district: z.string().nullable(),
  inflowSourceId: integer.nullable(),
  inflowSourceName: z.string().nullable(),
  startedAt: serverDateTime,
  myPhone: phoneRefSchema.nullable(),
  answeredByName: z.string().nullable(),
  answeredVia: answeredViaSchema.nullable(),
  answeredAt: serverDateTime.nullable(),
  answeredPhone: phoneRefSchema.nullable(),
  pickedUp: z.boolean(),
  today: z.object({
    sameRegionCount: integer.nullable(),
    sameInflowSourceCount: integer.nullable(),
  }),
  history: z
    .object({
      previousCallCount: integer,
      recent: z.array(previousCallSchema),
    })
    .nullable(),
});
export type CallCard = z.infer<typeof callCardSchema>;

// 메모는 누구나 고치고 마지막 내용만 남는다.
export const callMemoSchema = z.object({
  content: z.string(),
  updatedByUserId: z.string(),
  updatedByName: z.string(),
  updatedAt: serverDateTime,
});
export type CallMemo = z.infer<typeof callMemoSchema>;

// 울린 시점에 그 자리에 배정돼 있던 상담사다. 지금 배정과 다를 수 있다.
export const callRingSchema = z.object({
  phone: phoneRefSchema,
  userId: z.string().nullable(),
  userName: z.string().nullable(),
  rangAt: serverDateTime,
});
export type CallRing = z.infer<typeof callRingSchema>;

// 녹음 파일은 서버에 없고 phone 자리의 PC 에 있다. 그 PC 의 프로그램이 fileName 으로 자기 녹취 폴더에서 찾는다.
export const callRecordingSchema = z.object({
  id: integer,
  phone: phoneRefSchema,
  fileName: z.string(),
  reportedAt: serverDateTime,
});
export type CallRecording = z.infer<typeof callRecordingSchema>;

// 받은 키폰 · 사람의 근거: programAnswered 면 상담사 프로그램이 그 순간에 알린 것, inboundConfirmed 면 센트릭스 수신 이력,
// 둘 다 아니면 마지막으로 울린 키폰으로 추정한 값이다. pickedUp 이면 받은 키폰은 울린 순서(rings)에 없다.
// recordings 가 비어 있으면 녹음 기록이 없다.
// 지역 · 유입 경로 · 브랜드는 통화 시점의 복사본이다. ID 가 null 인데 이름이 있으면 그 기준 정보가 지워진 것이다.
export const callDetailSchema = z.object({
  callId: integer,
  status: callStatusSchema,
  callerNumber: z.string().nullable(),
  virtualNumber: z.string().nullable(),
  brandId: integer.nullable(),
  brandName: z.string().nullable(),
  brandSource: assignSourceSchema.nullable(),
  regionId: z.string().nullable(),
  regionName: z.string().nullable(),
  district: z.string().nullable(),
  inflowSourceId: integer.nullable(),
  inflowSourceName: z.string().nullable(),
  startedAt: serverDateTime,
  connectedAt: serverDateTime.nullable(),
  endedAt: serverDateTime.nullable(),
  inDurationSec: integer.nullable(),
  outDurationSec: integer.nullable(),
  closedFrom: z.string().nullable(),
  answeredPhone: phoneRefSchema.nullable(),
  answeredByUserId: z.string().nullable(),
  answeredByName: z.string().nullable(),
  answeredBySource: assignSourceSchema.nullable(),
  answeredVia: answeredViaSchema.nullable(),
  inboundConfirmed: z.boolean(),
  programAnswered: z.boolean(),
  pickedUp: z.boolean(),
  rings: z.array(callRingSchema),
  recordings: z.array(callRecordingSchema),
  memo: callMemoSchema.nullable(),
  sameCallerCount: integer,
});
export type CallDetail = z.infer<typeof callDetailSchema>;

// 통화내역 한 줄. 통화 시간은 둘 중 무엇이 맞는지 업체 규격에 없어서 둘 다 온다.
export const callSummarySchema = z.object({
  callId: integer,
  status: callStatusSchema,
  callerNumber: z.string().nullable(),
  virtualNumber: z.string().nullable(),
  brandId: integer.nullable(),
  brandName: z.string().nullable(),
  brandSource: assignSourceSchema.nullable(),
  regionId: z.string().nullable(),
  regionName: z.string().nullable(),
  district: z.string().nullable(),
  inflowSourceId: integer.nullable(),
  inflowSourceName: z.string().nullable(),
  startedAt: serverDateTime,
  connectedAt: serverDateTime.nullable(),
  endedAt: serverDateTime.nullable(),
  inDurationSec: integer.nullable(),
  outDurationSec: integer.nullable(),
  answeredByUserId: z.string().nullable(),
  answeredByName: z.string().nullable(),
  answeredVia: answeredViaSchema.nullable(),
  pickedUp: z.boolean(),
  memo: z.string().nullable(),
});
export type CallSummary = z.infer<typeof callSummarySchema>;

// 검색 결과의 고객 번호 묶음. callerNumber 가 null 이면 표시 제한 통화를 한데 모은 묶음이다.
// totalCallCount 는 조건과 상관없는 그 번호의 전체 통화 수, calls 는 조건에 맞은 통화(최신순, 묶음당 최대 50건)다.
export const callerGroupSchema = z.object({
  callerNumber: z.string().nullable(),
  totalCallCount: integer,
  matchedCount: integer,
  lastCallAt: serverDateTime,
  lastRegionId: z.string().nullable(),
  lastRegionName: z.string().nullable(),
  lastDistrict: z.string().nullable(),
  agentNames: z.array(z.string()),
  calls: z.array(callSummarySchema),
});
export type CallerGroup = z.infer<typeof callerGroupSchema>;

// 모든 상담사가 보는 "지금 울리는 통화" 한 줄.
// unlocatedFrom: 이 시각까지 울린 자리가 없으면 "수신 위치 미확인"으로 보인다(울렸으면 null).
// visibleUntil: 이 시각이 지나면 목록에서 뺀다. 둘 다 서버 타이머가 아니라 화면이 서버 시각으로 판단한다.
// answeredAt: 상담사 프로그램이 받았다고 알린 때. 값이 있으면 통화 중이고, current* 는 받은 키폰 · 상담사다.
export const liveCallSchema = z.object({
  callId: integer,
  status: callStatusSchema,
  callerNumber: z.string().nullable(),
  virtualNumber: z.string().nullable(),
  brandName: z.string().nullable(),
  receivedAt: serverDateTime,
  unlocatedFrom: serverDateTime.nullable(),
  visibleUntil: serverDateTime,
  currentPhoneLabel: z.string().nullable(),
  currentUserName: z.string().nullable(),
  answeredAt: serverDateTime.nullable(),
  pickedUp: z.boolean(),
});
export type LiveCall = z.infer<typeof liveCallSchema>;

// 접속 · 재접속 때 한 번 받아 화면을 맞춘다. serverTime 으로 PC 시계와의 차이를 잰다.
export const liveSnapshotSchema = z.object({
  serverTime: serverDateTime,
  live: z.array(liveCallSchema),
  myCards: z.array(callCardSchema),
});
export type LiveSnapshot = z.infer<typeof liveSnapshotSchema>;

// 내 키폰의 받음 · 끝을 알린 결과. callId 가 null 이면 맞는 통화가 없었다(오류가 아니다).
export const phoneSignalResultSchema = z.object({
  callId: integer.nullable(),
});
export type PhoneSignalResult = z.infer<typeof phoneSignalResultSchema>;

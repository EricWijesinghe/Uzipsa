import { z } from 'zod';

import { callCardSchema, liveCallSchema } from './call';
import { describeIssues } from './issues';
import { integer, serverDateTime } from './primitives';

// 서버가 WebSocket 으로 보내는 메시지의 종류.
export const CALL_MESSAGE_TYPES = [
  // 내 자리 키폰이 울렸다.
  'CALL_RING',
  // 내 자리에서 울리던 통화가 다른 키폰으로 넘어갔다.
  'CALL_PASSED',
  // 내 키폰이 받았다. 내 자리에서 울린 적 없는 통화(당겨받음)면 카드가 새로 생긴다.
  'CALL_ANSWERED',
  // 카드 내용이 바뀌었다(브랜드가 늦게 붙는 등).
  'CALL_UPDATED',
  // 통화가 끝났다(받음 · 부재중). 카드는 닫지 않는다 — 상담사가 닫는다.
  'CALL_ENDED',
  // 실시간 목록에 넣거나 고친다.
  'LIVE_UPSERT',
  // 실시간 목록에서 뺀다.
  'LIVE_REMOVE',
] as const;
export type CallMessageType = (typeof CALL_MESSAGE_TYPES)[number];

function cardMessage<Type extends CallMessageType>(
  type: Type,
): z.ZodObject<{
  type: z.ZodLiteral<Type>;
  serverTime: typeof serverDateTime;
  payload: typeof callCardSchema;
}> {
  return z.object({ type: z.literal(type), serverTime: serverDateTime, payload: callCardSchema });
}

// 봉투는 { type, serverTime, payload } 다. serverTime 으로 PC 시계와의 차이를 잰다.
export const callMessageSchema = z.discriminatedUnion('type', [
  cardMessage('CALL_RING'),
  cardMessage('CALL_PASSED'),
  cardMessage('CALL_ANSWERED'),
  cardMessage('CALL_UPDATED'),
  cardMessage('CALL_ENDED'),
  z.object({
    type: z.literal('LIVE_UPSERT'),
    serverTime: serverDateTime,
    payload: liveCallSchema,
  }),
  z.object({
    type: z.literal('LIVE_REMOVE'),
    serverTime: serverDateTime,
    payload: z.object({ callId: integer }),
  }),
]);
export type CallMessage = z.infer<typeof callMessageSchema>;

export type ParsedCallMessage =
  | { readonly kind: 'message'; readonly message: CallMessage }
  // 화면이 모르는 종류다. 서버가 새 종류를 더해도 먼저 깔린 화면이 멎지 않도록 버린다.
  | { readonly kind: 'unknown' }
  // 아는 종류인데 약속한 모양이 아니다. 어긋난 자리만 남긴다.
  | { readonly kind: 'invalid'; readonly reason: string };

const typedSchema = z.object({ type: z.string() });

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

export function parseCallMessage(body: string): ParsedCallMessage {
  const typed = typedSchema.safeParse(parseJson(body));
  if (!typed.success) {
    return { kind: 'invalid', reason: '봉투가 아니다' };
  }
  if (!CALL_MESSAGE_TYPES.some((type) => type === typed.data.type)) {
    return { kind: 'unknown' };
  }
  const message = callMessageSchema.safeParse(parseJson(body));
  return message.success
    ? { kind: 'message', message: message.data }
    : { kind: 'invalid', reason: `${typed.data.type}: ${describeIssues(message.error)}` };
}

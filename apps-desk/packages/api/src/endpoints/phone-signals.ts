import { phoneSignalResultSchema } from '../schema/call';

import type { HttpClient } from '../http/client';
import type { PhoneSignalResult } from '../schema/call';

export interface PhoneAnswered {
  readonly phoneId: number;
  // 키폰이 알려 준 상대 번호 그대로. 모르면 비운다(그때는 내 키폰에서 울리던 통화가 하나일 때만 맞춰진다).
  readonly callerNumber?: string | undefined;
}

// 상담사 프로그램이 내 키폰의 받음 · 끝을 그 순간에 서버에 알린다. 내게 배정된 키폰으로만 알릴 수 있다(PHONE_NOT_MINE).
export interface PhoneSignalsApi {
  readonly answered: (signal: PhoneAnswered) => Promise<PhoneSignalResult>;
  // 키폰은 한 번에 한 통화만 하므로 어느 통화인지는 서버가 안다.
  readonly ended: (phoneId: number) => Promise<PhoneSignalResult>;
}

export function createPhoneSignalsApi(http: HttpClient): PhoneSignalsApi {
  return {
    answered: async (signal) =>
      http.post('/v1/desk/signals/answered', phoneSignalResultSchema, { body: signal }),
    ended: async (phoneId) =>
      http.post('/v1/desk/signals/ended', phoneSignalResultSchema, { body: { phoneId } }),
  };
}

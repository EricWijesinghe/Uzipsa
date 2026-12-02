import { phoneLoginSchema } from '../schema/phone';
import { nothing } from '../schema/primitives';

import type { HttpClient } from '../http/client';
import type { PhoneLogin } from '../schema/phone';

// 상담사 프로그램이 내 키폰에 붙을 때 쓴다. 내게 배정된 키폰만 된다(PHONE_NOT_MINE).
export interface PhonesApi {
  readonly centrexLogin: (phoneId: number) => Promise<PhoneLogin>;
  // 키폰에 붙어 있는 동안 1분마다 부른다. 소식이 3분 넘게 끊기면 서버가 꺼진 것으로 본다.
  readonly programConnected: (phoneId: number) => Promise<void>;
  readonly programDisconnected: (phoneId: number) => Promise<void>;
}

export function createPhonesApi(http: HttpClient): PhonesApi {
  return {
    centrexLogin: async (phoneId) =>
      http.get(`/v1/desk/phones/${phoneId}/centrex-login`, phoneLoginSchema),
    programConnected: async (phoneId) => http.put(`/v1/desk/phones/${phoneId}/program`, nothing),
    programDisconnected: async (phoneId) =>
      http.delete(`/v1/desk/phones/${phoneId}/program`, nothing),
  };
}

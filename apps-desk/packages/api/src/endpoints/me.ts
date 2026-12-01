import { myProfileSchema } from '../schema/user';

import type { CallOptions, HttpClient } from '../http/client';
import type { MyProfile } from '../schema/user';

// 비밀번호 바꾸기는 데스크에 없다. 직원 비밀번호는 콘솔에서 관리자가 초기화한다.
export interface MeApi {
  readonly get: (options?: CallOptions) => Promise<MyProfile>;
}

export function createMeApi(http: HttpClient): MeApi {
  return {
    get: async (options) => http.get('/v1/desk/me', myProfileSchema, options),
  };
}

import { ApiError, isApiError } from '../http/api-error';
import { staffLoginResultSchema, tokenPairSchema } from '../schema/auth';
import { nothing } from '../schema/primitives';

import type { SessionControl } from '../auth/session';
import type { HttpClient } from '../http/client';
import type { MfaRequired } from '../schema/auth';
import type { MyProfile } from '../schema/user';

// 직원 로그인. 아이디는 콘솔과 같은 이메일이다. 2단계 인증이 켜진 계정은 첫 시도가 MFA_CODE_REQUIRED 로 끝나고,
// 화면이 인증 앱의 코드를 받아 code 를 채워 다시 부른다.
export interface LoginRequest {
  readonly loginId: string;
  readonly password: string;
  readonly code?: string | undefined;
}

export interface AuthApi {
  readonly login: (request: LoginRequest) => Promise<MyProfile>;
  readonly logout: () => Promise<void>;
}

const UNAUTHORIZED = 401;
const TOO_MANY = 429;

function failure(code: string, status = UNAUTHORIZED): ApiError {
  return new ApiError({ kind: 'server', message: `login: ${code}`, status, code });
}

// 서버의 401 은 "아이디나 비밀번호(코드)가 틀렸다"다. 다시 로그인하라는 뜻의 일반 401 과 화면 문구를 가른다.
function renamed(error: unknown, wrong: string): unknown {
  if (!isApiError(error) || error.kind !== 'server') {
    return error;
  }
  if (error.status === UNAUTHORIZED) {
    return failure(wrong);
  }
  return error.status === TOO_MANY ? failure('TOO_MANY_LOGIN_FAILURES', TOO_MANY) : error;
}

function pendingOf(result: MfaRequired): MfaRequired {
  if (result.enrol) {
    throw failure('MFA_ENROL_REQUIRED');
  }
  if (!result.methods.includes('totp')) {
    throw failure('MFA_TOTP_REQUIRED');
  }
  return result;
}

export function createAuthApi(
  http: HttpClient,
  session: SessionControl,
  loadProfile: () => Promise<MyProfile>,
): AuthApi {
  // 비밀번호가 맞아 코드를 기다리는 로그인. 같은 이메일로 코드를 보낼 때만 쓴다(5분 뒤 서버가 거절한다).
  let pending: { readonly loginId: string; readonly mfaToken: string } | null = null;

  async function withPassword(request: LoginRequest): Promise<void> {
    const result = await http
      .post('/v1/auth/staff/login', staffLoginResultSchema, {
        body: { email: request.loginId.trim(), password: request.password },
        anonymous: true,
      })
      .catch((error: unknown) => {
        throw renamed(error, 'INVALID_CREDENTIALS');
      });
    if ('mfaRequired' in result) {
      pending = { loginId: request.loginId.trim(), mfaToken: pendingOf(result).mfaToken };
      throw failure('MFA_CODE_REQUIRED');
    }
    await session.accept(result);
  }

  async function withCode(mfaToken: string, code: string): Promise<void> {
    const tokens = await http
      .post('/v1/auth/staff/login/verify', tokenPairSchema, {
        body: { mfaToken, code },
        anonymous: true,
      })
      .catch((error: unknown) => {
        throw renamed(error, 'INVALID_CODE');
      });
    pending = null;
    await session.accept(tokens);
  }

  return {
    login: async (request) => {
      const code = request.code?.trim() ?? '';
      if (code !== '' && pending !== null && pending.loginId === request.loginId.trim()) {
        await withCode(pending.mfaToken, code);
      } else {
        await withPassword(request);
      }
      return loadProfile();
    },
    logout: async () => {
      try {
        await session.getAccessToken();
        const refreshToken = session.refreshToken();
        if (refreshToken !== null) {
          await http.post('/v1/auth/logout', nothing, { body: { refreshToken } });
        }
      } catch {
        // 서버에 못 알려도 이 PC 에서는 로그아웃한다. 갱신 토큰은 서버에서 만료된다.
      } finally {
        pending = null;
        await session.end('logout');
      }
    },
  };
}

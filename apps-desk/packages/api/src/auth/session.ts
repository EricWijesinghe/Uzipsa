import { ApiError, isRejection } from '../http/api-error';
import { tokenPairSchema } from '../schema/auth';

import type { Transport } from '../http/transport';
import type { TokenPair } from '../schema/auth';
import type { RefreshTokenStore } from './token-store';

// expired: 갱신 토큰이 더는 통하지 않는다(만료 · 계정 중지 · 다른 곳에서 세션이 끊김).
export type SignOutReason = 'expired' | 'logout' | 'password-changed';

export interface Session {
  // 저장해 둔 갱신 토큰으로 다시 로그인한다. 앱을 켤 때 한 번 부른다. 로그인된 상태가 되면 true.
  readonly restore: () => Promise<boolean>;
  readonly isSignedIn: () => boolean;
  // 곧 만료될 토큰이면 먼저 갱신하고 준다. WebSocket 을 붙일 때도 이 값을 쓴다.
  readonly getAccessToken: () => Promise<string>;
  readonly onSignedOut: (listener: (reason: SignOutReason) => void) => () => void;
}

export interface SessionControl extends Session {
  readonly accept: (tokens: TokenPair) => Promise<void>;
  readonly end: (reason: SignOutReason) => Promise<void>;
  // 서버가 이 접근 토큰을 401 로 거절했을 때 부른다. 그 사이 다른 요청이 이미 갱신했으면 새 값을 그대로 준다.
  readonly renewAfterRejection: (rejectedAccessToken: string) => Promise<string>;
  readonly refreshToken: () => string | null;
  // 로그인한 직원의 id. 로그인 전이면 null.
  readonly subject: () => string | null;
}

export interface SessionOptions {
  readonly transport: Transport;
  readonly store: RefreshTokenStore;
  readonly now?: (() => number) | undefined;
}

// 만료 직전의 토큰으로 보낸 요청이 가는 길에 만료되지 않도록, 이만큼 남았을 때부터 갱신한다.
const RENEW_MARGIN_MS = 60_000;

const REFRESH_PATH = '/v1/auth/refresh';
// 토큰에서 만료 시각을 못 읽을 때 쓰는 접근 토큰의 수명. 서버(Auth.ACCESS_TTL_MIN)와 같다.
export const ACCESS_TTL_FALLBACK_MS = 15 * 60 * 1000;

// 접근 토큰(JWT)의 exp. 서명은 서버가 본다 — 여기서는 언제 갱신할지만 정한다.
export function accessExpiresAt(accessToken: string, now: number): number {
  try {
    const payload = accessToken.split('.')[1] ?? '';
    const json: unknown = JSON.parse(atob(payload.replace(/-/gu, '+').replace(/_/gu, '/')));
    if (
      typeof json === 'object' &&
      json !== null &&
      'exp' in json &&
      typeof json.exp === 'number'
    ) {
      return json.exp * 1000;
    }
  } catch {
    // 아래 기본값으로 간다.
  }
  return now + ACCESS_TTL_FALLBACK_MS;
}

function signedOutError(): ApiError {
  return new ApiError({ kind: 'signed-out', message: '로그인하지 않았다' });
}

export function createSession(options: SessionOptions): SessionControl {
  const now = options.now ?? Date.now;
  const listeners = new Set<(reason: SignOutReason) => void>();
  let accessToken: string | null = null;
  let expiresAt = 0;
  let refreshToken: string | null = null;
  let subject: string | null = null;
  let renewing: Promise<string> | null = null;
  // 세션이 끝날 때마다 올린다. 갱신 응답이 돌아왔을 때 그 사이 로그아웃했는지 알아보는 데 쓴다.
  let ended = 0;

  // 보관소가 실패해도(파일을 쓰지 못함 · 지우지 못함) 세션의 흐름은 끊지 않는다. 됐는지만 돌려준다.
  async function quietly(action: () => Promise<void>): Promise<boolean> {
    try {
      await action();
      return true;
    } catch {
      return false;
    }
  }

  async function accept(tokens: TokenPair): Promise<void> {
    accessToken = tokens.accessToken;
    expiresAt = accessExpiresAt(tokens.accessToken, now());
    subject = tokens.subject;
    refreshToken = tokens.refreshToken;
    // 서버는 갱신할 때마다 갱신 토큰을 새것으로 바꾼다. 저장을 빼먹으면 다음에 켰을 때 옛 것을 보내게 된다.
    const stored = await quietly(async () => options.store.save(tokens.refreshToken));
    // 저장하지 못했으면 켜 둔 동안은 메모리의 토큰으로 이어 가고(여기서 던지면 서버에는 세션이 생겼는데 화면은
    // 로그인 실패로 남는다), 보관해 둔 옛 토큰은 지운다. 남겨 두면 다음에 켤 때 이미 쓴 토큰을 보내고, 서버는
    // 그것을 훔친 것으로 보아 이 계정의 세션을 모두 끊는다. 지워 두면 다음에는 로그인부터 다시 한다.
    if (!stored) {
      await quietly(async () => options.store.clear());
    }
  }

  async function end(reason: SignOutReason): Promise<void> {
    if (refreshToken === null) {
      return;
    }
    ended += 1;
    accessToken = null;
    expiresAt = 0;
    refreshToken = null;
    subject = null;
    // 지우지 못해도 세션이 끝난 것은 알린다. 알리지 않으면 화면은 로그인된 채로 남고 실시간 연결도 멈추지 않는다.
    await quietly(async () => options.store.clear());
    for (const listener of listeners) {
      listener(reason);
    }
  }

  async function renewOnce(used: string): Promise<string> {
    const startedAt = ended;
    try {
      const tokens = await options.transport.request({
        method: 'POST',
        path: REFRESH_PATH,
        schema: tokenPairSchema,
        body: { refreshToken: used },
      });
      // 갱신을 기다리는 사이 로그아웃했다. 늦게 온 토큰을 받아들이면 로그아웃한 세션이 되살아난다.
      if (ended !== startedAt) {
        throw signedOutError();
      }
      await accept(tokens);
      return tokens.accessToken;
    } catch (error) {
      if (isRejection(error)) {
        await end('expired');
      }
      throw error;
    }
  }

  // 갱신은 한 번에 하나만 보낸다. 서버는 한 번 쓴 갱신 토큰이 다시 오면 훔친 것으로 보고
  // 그 사람의 모든 세션을 끊는다 — 요청 둘이 같은 토큰으로 동시에 갱신하면 스스로 로그아웃된다.
  async function renew(): Promise<string> {
    if (renewing !== null) {
      return renewing;
    }
    if (refreshToken === null) {
      throw signedOutError();
    }
    const attempt = renewOnce(refreshToken).finally(() => {
      renewing = null;
    });
    renewing = attempt;
    return attempt;
  }

  async function current(): Promise<string> {
    if (accessToken !== null && now() < expiresAt - RENEW_MARGIN_MS) {
      return accessToken;
    }
    return renew();
  }

  return {
    accept,
    end,
    refreshToken: () => refreshToken,
    subject: () => subject,
    isSignedIn: () => refreshToken !== null,
    restore: async () => {
      refreshToken ??= await options.store.load();
      if (refreshToken === null) {
        return false;
      }
      try {
        // 앞서 받아 둔 접근 토큰이 살아 있으면 다시 갱신하지 않는다. 갱신할 때마다 갱신 토큰이 바뀌는데,
        // 내 정보를 못 받아 되풀이해 부르는 동안 서버의 토큰만 계속 돌게 된다.
        await current();
        return true;
      } catch (error) {
        // 거절이면 위에서 이미 로그아웃 처리했다. 연결 문제는 세션을 남겨 두고 올린다 — 다시 시도하면 된다.
        if (isRejection(error)) {
          return false;
        }
        throw error;
      }
    },
    getAccessToken: current,
    renewAfterRejection: async (rejectedAccessToken) => {
      if (accessToken !== null && accessToken !== rejectedAccessToken) {
        return accessToken;
      }
      return renew();
    },
    onSignedOut: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
  };
}

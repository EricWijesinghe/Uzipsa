import { createSession } from './auth/session';
import { createAuthApi } from './endpoints/auth';
import { createBookingsApi } from './endpoints/bookings';
import { createCallsApi } from './endpoints/calls';
import { createCatalogApi } from './endpoints/catalog';
import { createMeApi } from './endpoints/me';
import { createPhoneSignalsApi } from './endpoints/phone-signals';
import { createPhonesApi } from './endpoints/phones';
import { createHttpClient } from './http/client';
import { createTransport } from './http/transport';
import { createRealtime } from './realtime/realtime';

import type { Session } from './auth/session';
import type { RefreshTokenStore } from './auth/token-store';
import type { AuthApi } from './endpoints/auth';
import type { BookingsApi } from './endpoints/bookings';
import type { CallsApi } from './endpoints/calls';
import type { CatalogApi } from './endpoints/catalog';
import type { MeApi } from './endpoints/me';
import type { PhoneSignalsApi } from './endpoints/phone-signals';
import type { PhonesApi } from './endpoints/phones';
import type { FetchFunction } from './http/transport';
import type { Realtime, RealtimeSocket } from './realtime/realtime';

export interface ApiOptions {
  // 서버 주소("https://호스트"). 화면이 서버와 같은 출처에서 뜨면 빈 글자.
  readonly baseUrl: string;
  readonly refreshTokenStore: RefreshTokenStore;
  readonly fetch?: FetchFunction | undefined;
  readonly timeoutMs?: number | undefined;
  readonly now?: (() => number) | undefined;
  // 실시간 연결의 소켓을 만드는 법. 넣지 않으면 브라우저의 WebSocket 을 쓴다.
  readonly createWebSocket?: ((url: string) => RealtimeSocket) | undefined;
}

export interface Api {
  readonly session: Session;
  readonly auth: AuthApi;
  readonly me: MeApi;
  readonly calls: CallsApi;
  readonly bookings: BookingsApi;
  readonly phoneSignals: PhoneSignalsApi;
  readonly phones: PhonesApi;
  readonly catalog: CatalogApi;
  // 내 자리 울림 카드와 실시간 통화 목록. start 를 부르기 전에는 붙지 않는다.
  readonly realtime: Realtime;
}

// 앱마다 하나만 만든다. 둘을 만들어 같은 갱신 토큰을 쓰면 서로의 갱신이 재사용으로 잡혀 모든 세션이 끊긴다.
export function createApi(options: ApiOptions): Api {
  const transport = createTransport({
    baseUrl: options.baseUrl,
    fetch: options.fetch,
    timeoutMs: options.timeoutMs,
  });
  const session = createSession({ transport, store: options.refreshTokenStore, now: options.now });
  const http = createHttpClient({ transport, session });
  const me = createMeApi(http);
  return {
    session: {
      restore: session.restore,
      isSignedIn: session.isSignedIn,
      getAccessToken: session.getAccessToken,
      onSignedOut: session.onSignedOut,
    },
    auth: createAuthApi(http, session, async () => me.get()),
    me,
    calls: createCallsApi(http),
    bookings: createBookingsApi(http),
    phoneSignals: createPhoneSignalsApi(http),
    phones: createPhonesApi(http),
    catalog: createCatalogApi(http),
    realtime: createRealtime({
      baseUrl: options.baseUrl,
      session,
      http,
      createSocket: options.createWebSocket,
    }),
  };
}

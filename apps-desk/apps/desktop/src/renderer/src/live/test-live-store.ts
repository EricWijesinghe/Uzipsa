import { createApi, createMemoryTokenStore } from '@desk/api';
import {
  createFakeHubServer,
  createFakeServer,
  json,
  serverResponses,
  success,
} from '@desk/api/testing';

import { createAuthStore } from '../app/auth-store';
import { onTestEnd } from '../test-cleanup';

import { createLiveStore } from './live-store';

import type { ConnectionStatus } from '../../../shared/bridge';
import type { AuthStore } from '../app/auth-store';
import type { LiveStore } from './live-store';
import type { Api } from '@desk/api';
import type { FakeHubServer, FakeServer } from '@desk/api/testing';

export const REFRESH = '/v1/auth/refresh';
export const LIVE = '/v1/desk/calls/live';
export const MY_CALLS = '/user/queue/calls';
export const LIVE_CALLS = '/topic/calls/live';
// 서버 시각 14:05:00 의 조용한 목록.
export const QUIET = { serverTime: '2026-11-10T14:05:00', live: [], myCards: [] };

export interface LiveFixture {
  readonly server: FakeServer;
  readonly stomp: FakeHubServer;
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
  // 알림 영역 아이콘에 알린 연결 상태.
  readonly shown: ConnectionStatus[];
}

// 화면 없이 로그인 상태 · 실시간 연결 · 가짜 서버만 엮은 앱. 아직 켜지 않았다.
export function setUpLive(refreshToken: string | null = 'refresh-token-value'): LiveFixture {
  const server = createFakeServer();
  server.on('POST', REFRESH, () => json(200, serverResponses.tokenRefresh));
  server.on('POST', '/v1/auth/logout', () => json(200, serverResponses.ok));
  server.on('GET', '/v1/desk/me', () => json(200, serverResponses.me));
  server.on('GET', LIVE, () => success(QUIET));
  const stomp = createFakeHubServer();
  const api = createApi({
    baseUrl: server.baseUrl,
    refreshTokenStore: createMemoryTokenStore(refreshToken),
    fetch: server.fetch,
    createWebSocket: stomp.createSocket,
  });
  const auth = createAuthStore({
    api,
    loadRefreshToken: async () => Promise.resolve(refreshToken),
    setWindowMode: () => undefined,
  });
  onTestEnd(auth.dispose);
  const shown: ConnectionStatus[] = [];
  const live = createLiveStore({
    api,
    auth,
    setConnectionStatus: (status) => {
      shown.push(status);
    },
  });
  return { server, stomp, api, auth, live, shown };
}

export function callIds(live: LiveStore): number[] {
  return live.getState().calls.map((call) => call.callId);
}

export function cardStatuses(live: LiveStore): string[] {
  return live.getState().cards.map((mine) => `${mine.card.callId} ${mine.card.status}`);
}

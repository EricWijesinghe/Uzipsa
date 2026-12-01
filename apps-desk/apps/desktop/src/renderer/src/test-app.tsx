import { createApi, createMemoryTokenStore } from '@desk/api';
import {
  createFakeHubServer,
  createFakeServer,
  json,
  serverResponses,
  success,
} from '@desk/api/testing';
import { UiProvider } from '@desk/ui';
import { act } from 'react';
import { createMemoryRouter } from 'react-router';

import { App } from './app/App';
import { ApiContext } from './app/api-context';
import { AuthContext } from './app/auth-context';
import { createAuthStore } from './app/auth-store';
import { describeError, logRealtime } from './app/connection-log';
import { resetRouteOnSignOut } from './app/sign-out-route';
import { DeskContext } from './desk/desk-context';
import { createDeskStores } from './desk/desk-stores';
import { startPopupFeed } from './desk/popup-feed';
import { HistoryContext } from './history/history-context';
import { createHistoryStores } from './history/history-stores';
import { KeyphoneContext } from './keyphone/keyphone-context';
import { createKeyphoneStore } from './keyphone/keyphone-store';
import { readPcSeat, storePcSeat } from './keyphone/pc-seat';
import { LiveContext } from './live/live-context';
import { createLiveStore } from './live/live-store';
import { RecordingsContext } from './recordings/recordings-context';
import { createRecordingsStore } from './recordings/recordings-store';
import { routes } from './routes';
import { SearchContext } from './search/search-context';
import { createSearchStore } from './search/search-store';
import { DESK_PATH } from './shell/pages';
import { onTestEnd } from './test-cleanup';

import type { AuthStore } from './app/auth-store';
import type { DeskStores } from './desk/desk-context';
import type { HistoryStore } from './history/history-store';
import type { KeyphoneStore } from './keyphone/keyphone-store-types';
import type { LiveStore } from './live/live-store';
import type { RecordingsStore } from './recordings/recordings-store';
import type { SearchStore } from './search/search-store';
import type { Api } from '@desk/api';
import type { FakeHubServer, FakeServer } from '@desk/api/testing';
import type { ReactElement } from 'react';

export type TestRouter = ReturnType<typeof createMemoryRouter>;

export interface TestAppOptions {
  readonly path?: string;
  // 보관돼 있는 갱신 토큰. null 이면 로그인한 적 없는 PC 다.
  readonly refreshToken?: string | null;
}

export interface TestApp {
  readonly server: FakeServer;
  // 서버의 실시간 연결. 메시지를 보내거나 끊어 볼 수 있다.
  readonly stomp: FakeHubServer;
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
  readonly keyphone: KeyphoneStore;
  readonly recordings: RecordingsStore;
  readonly desk: DeskStores;
  readonly history: HistoryStore;
  readonly search: SearchStore;
  readonly router: TestRouter;
  readonly element: ReactElement;
  // 앱을 켠다: 보관해 둔 토큰으로 로그인해 보고, 실시간 연결이 붙어 서버와 맞출 때까지 기다린다.
  // 진짜 타이머로 기다리므로 가짜 타이머를 켜기 전에 부른다.
  readonly start: () => Promise<void>;
}

// 실시간 목록의 기본 응답: 울리는 통화가 없다.
export const QUIET_SNAPSHOT = { serverTime: '2026-11-10T14:05:00', live: [], myCards: [] };
// 브랜드 정하기에서 고를 브랜드.
export const BRANDS = [
  { id: 1, name: '가브랜드' },
  { id: 2, name: '나브랜드' },
];
// 견적에서 고를 지역(우집사 regions.code). 견본의 통화는 광주에서 온다.
export const REGIONS = [
  { id: 'gwangju', name: '광주' },
  { id: 'mokpo', name: '목포' },
];
// 메모 아래의 빠른 태그. 앞의 여섯 개에 Alt+1 ~ 6 이 붙는다.
export const QUICK_TAGS = [
  { id: 1, name: '견적만 문의' },
  { id: 2, name: '예약 확정' },
  { id: 3, name: '날짜 조율 필요' },
  { id: 4, name: '할인 요청' },
  { id: 5, name: '문자로 견적서 요청' },
  { id: 6, name: '다시 연락주기로 함' },
];
// 오늘 들어온 전화의 기본 응답: 아직 한 통도 없다.
export const NO_CALLS = {
  currentPage: 0,
  totalPages: 0,
  totalElements: 0,
  size: 100,
  first: true,
  last: true,
  hasNext: false,
  hasPrevious: false,
  content: [],
};

async function nextTurn(): Promise<void> {
  await new Promise<void>((resolve) => {
    setTimeout(resolve, 0);
  });
}

async function until(done: () => boolean, turns = 200): Promise<void> {
  if (done() || turns === 0) {
    return;
  }
  await nextTurn();
  await until(done, turns - 1);
}

// 테스트에서 앱 전체를 띄울 때 쓴다. 서버는 가짜지만 응답은 서버가 실제로 내는 견본이고,
// 그 앞의 API · 세션 코드는 진짜가 돈다. 기본은 김상담(agent02, 자리 2)이 로그인돼 있는 PC 다.
export function createTestApp(options: TestAppOptions = {}): TestApp {
  const refreshToken =
    options.refreshToken === undefined ? 'refresh-token-value' : options.refreshToken;
  const server = createFakeServer();
  server.on('POST', '/v1/auth/refresh', () => json(200, serverResponses.tokenRefresh));
  server.on('POST', '/v1/auth/staff/login', () => json(200, serverResponses.login));
  server.on('POST', '/v1/auth/logout', () => json(200, serverResponses.ok));
  server.on('GET', '/v1/desk/me', () => json(200, serverResponses.me));
  server.on('GET', '/v1/desk/calls/live', () => success(QUIET_SNAPSHOT));
  server.on('GET', '/v1/desk/calls', () => success(NO_CALLS));
  // 검색의 기본 응답: 찾은 번호가 없다.
  server.on('GET', '/v1/desk/calls/by-caller', () => success({ ...NO_CALLS, size: 50 }));
  server.on('GET', '/v1/desk/brands', () => success(BRANDS));
  server.on('GET', '/v1/desk/users', () => json(200, serverResponses.users));
  server.on('GET', '/v1/desk/regions', () => success(REGIONS));
  server.on('GET', '/v1/desk/inflow-sources', () => json(200, serverResponses.inflowSources));
  server.on('GET', '/v1/desk/quick-tags', () => success(QUICK_TAGS));
  server.on('GET', '/v1/desk/quote', () => json(200, serverResponses.quote));
  // 내 키폰(자리 2 = 11)에 붙을 때 부르는 것들.
  server.on('GET', '/v1/desk/phones/11/centrex-login', () => json(200, serverResponses.phoneLogin));
  server.on('PUT', '/v1/desk/phones/11/program', () => json(200, serverResponses.ok));
  server.on('DELETE', '/v1/desk/phones/11/program', () => json(200, serverResponses.ok));
  const stomp = createFakeHubServer();

  const api = createApi({
    baseUrl: server.baseUrl,
    refreshTokenStore: createMemoryTokenStore(refreshToken),
    fetch: server.fetch,
    createWebSocket: stomp.createSocket,
  });
  // 앱과 같게: 붙지 못한 까닭을 연결 기록에 남긴다.
  onTestEnd(
    logRealtime(api.realtime, (entry) => {
      window.desktop.writeLog(entry);
    }),
  );
  const auth = createAuthStore({
    api,
    loadRefreshToken: async () => Promise.resolve(refreshToken),
    setWindowMode: (mode) => {
      window.desktop.setWindowMode(mode);
    },
    onUnreachable: (error) => {
      window.desktop.writeLog({ area: 'server', text: `서버에 닿지 못함 ${describeError(error)}` });
    },
  });
  onTestEnd(auth.dispose);
  const live = createLiveStore({
    api,
    auth,
    setConnectionStatus: (status) => {
      window.desktop.setConnectionStatus(status);
    },
  });
  const recordings = createRecordingsStore({
    api,
    auth,
    locate: async (query) => window.desktop.locateRecording(query),
  });
  onTestEnd(recordings.dispose);
  const keyphone = createKeyphoneStore({
    api,
    auth,
    live,
    bridge: {
      start: () => {
        window.desktop.startKeyphone();
      },
      stop: () => {
        window.desktop.stopKeyphone();
      },
      send: (command) => {
        window.desktop.sendKeyphone(command);
      },
      onEvent: (listener) => window.desktop.onKeyphoneEvent(listener),
    },
    seats: { read: readPcSeat, store: storePcSeat },
    onCallEnded: recordings.track,
    log: (text) => {
      window.desktop.writeLog({ area: 'keyphone', text });
    },
  });
  onTestEnd(keyphone.dispose);
  const desk = createDeskStores({ api, auth, live });
  const history = createHistoryStores({ api, auth, live, memos: desk.memos });
  const search = createSearchStore({ api, auth, live, memos: desk.memos });
  const router = createMemoryRouter(routes, { initialEntries: [options.path ?? '/'] });
  // 앱과 같게: 로그인이 풀리면 주소를 상담 화면으로 돌린다.
  onTestEnd(
    resetRouteOnSignOut(auth, (path) => {
      void router.navigate(path, { replace: true });
    }),
  );
  // 앱과 같게: 내 자리에서 울린 통화를 울림 알림창에 넘긴다.
  onTestEnd(
    startPopupFeed({
      live,
      tabs: desk.tabs,
      show: (feed) => {
        window.desktop.showPopups(feed);
      },
      onAction: (listener) => window.desktop.onPopupAction(listener),
      showDesk: () => {
        void router.navigate(DESK_PATH);
      },
    }),
  );
  // 붙어 있는 연결과 그 타이머가 다음 테스트로 넘어가지 않게 한다.
  onTestEnd(api.realtime.stop);

  return {
    server,
    stomp,
    api,
    auth,
    live,
    keyphone,
    recordings,
    desk,
    history: history.list,
    search,
    router,
    element: (
      <UiProvider>
        <ApiContext value={api}>
          <AuthContext value={auth}>
            <LiveContext value={live}>
              <KeyphoneContext value={keyphone}>
                <RecordingsContext value={recordings}>
                  <DeskContext value={desk}>
                    <HistoryContext value={history}>
                      <SearchContext value={search}>
                        <App router={router} />
                      </SearchContext>
                    </HistoryContext>
                  </DeskContext>
                </RecordingsContext>
              </KeyphoneContext>
            </LiveContext>
          </AuthContext>
        </ApiContext>
      </UiProvider>
    ),
    start: async () => {
      await act(async () => {
        await auth.start();
        // 로그인됐으면 실시간 연결이 붙어 서버와 맞추거나, 못 붙었다고 알릴 때까지.
        await until(
          () =>
            auth.getState().status !== 'signed-in' ||
            (live.getState().synced && desk.today.getState().loaded) ||
            ['reconnecting', 'offline'].includes(live.getState().connection),
        );
      });
    },
  };
}

export function resizeWindow(width: number): void {
  act(() => {
    window.innerWidth = width;
    window.dispatchEvent(new Event('resize'));
  });
}

export function currentUrl(router: TestRouter): string {
  const { pathname, search } = router.state.location;
  return `${pathname}${search}`;
}

import '@desk/ui/styles.css';
import './styles/appicon.css';
import './styles/shell.css';
import './styles/panes.css';
import './styles/desk.css';
import './styles/history.css';
import './styles/search.css';
import './styles/callparts.css';
import './styles/login.css';
import './styles/settings.css';

import { applyStoredTheme, getLang, PRODUCT_NAME, subscribeLang, t, UiProvider } from '@desk/ui';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createHashRouter } from 'react-router';

import { App } from './app/App';
import { ApiContext } from './app/api-context';
import { AuthContext } from './app/auth-context';
import { createAuthStore } from './app/auth-store';
import { describeError, logRealtime } from './app/connection-log';
import { createDesktopApi } from './app/desktop-api';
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

import type { LogEntry } from '../../shared/log';

applyStoredTheme();
// 알림 영역 메뉴처럼 main 이 그리는 글도 이 창이 고른 언어로 적게 한다.
// 작업 표시줄에 보이는 창 이름도 그 말로 적는다.
function tellLanguage(): void {
  window.desktop.setLanguage(getLang());
  document.title = t(PRODUCT_NAME);
}
tellLanguage();
subscribeLang(tellLanguage);

const container = document.getElementById('root');
if (container === null) {
  throw new Error('index.html 에 #root 가 없다');
}

const api = createDesktopApi();
// 서버 · 키폰과 붙지 못한 까닭을 이 PC 의 연결 기록에 남긴다.
const writeLog = (entry: LogEntry): void => {
  window.desktop.writeLog(entry);
};
logRealtime(api.realtime, writeLog);
const auth = createAuthStore({
  api,
  loadRefreshToken: async () => window.desktop.loadRefreshToken(),
  setWindowMode: (mode) => {
    window.desktop.setWindowMode(mode);
  },
  onUnreachable: (error) => {
    writeLog({ area: 'server', text: `서버에 닿지 못함 ${describeError(error)}` });
  },
});
// 로그인해 있는 동안 서버와의 실시간 연결을 붙여 둔다. 창을 닫아 숨겨도 이 화면은 살아 있어 울림을 계속 받는다.
const live = createLiveStore({
  api,
  auth,
  setConnectionStatus: (status) => {
    window.desktop.setConnectionStatus(status);
  },
});
// 로그인해 있는 동안 내 키폰에 붙어 있는다. 받는 순간과 끝난 순간을 서버에 알린다.
// 내 키폰으로 받은 통화의 녹음 파일이 이 PC 의 녹취 폴더에 놓이면 서버에 그 이름을 남긴다.
const recordings = createRecordingsStore({
  api,
  auth,
  locate: async (query) => window.desktop.locateRecording(query),
});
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
    writeLog({ area: 'keyphone', text });
  },
});
const desk = createDeskStores({ api, auth, live });
const history = createHistoryStores({ api, auth, live, memos: desk.memos });
const search = createSearchStore({ api, auth, live, memos: desk.memos });
// 주소의 # 뒤로 화면을 가른다. 개발 서버에서도, 설치본의 앱 전용 주소에서도 같은 파일(index.html) 하나로 뜬다.
const router = createHashRouter(routes);
resetRouteOnSignOut(auth, (path) => {
  void router.navigate(path, { replace: true });
});
// 내 자리에서 울린 통화를 울림 알림창(화면 오른쪽 아래의 작은 창)에도 보인다.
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
});

createRoot(container).render(
  <StrictMode>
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
  </StrictMode>,
);

// 보관해 둔 갱신 토큰으로 로그인해 본다. 창은 로그인 창으로 뜰지 상담 창으로 뜰지 정해진 뒤에 보인다.
void auth.start();

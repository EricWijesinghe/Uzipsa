import { app, dialog, Menu, net, protocol, safeStorage, session, shell } from 'electron';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

import iconFile from '../../resources/icon.png?asset';
import trayOfflineFile from '../../resources/tray-offline.png?asset';
import trayOfflineDoubleFile from '../../resources/tray-offline@2x.png?asset';
import trayOnlineFile from '../../resources/tray-online.png?asset';
import trayOnlineDoubleFile from '../../resources/tray-online@2x.png?asset';
import trayReconnectingFile from '../../resources/tray-reconnecting.png?asset';
import trayReconnectingDoubleFile from '../../resources/tray-reconnecting@2x.png?asset';
import trayFile from '../../resources/tray.png?asset';
import trayDoubleFile from '../../resources/tray@2x.png?asset';
import { IPC_CHANNEL } from '../shared/ipc';
import { serverAddress } from '../shared/server-address';

import { APP_SCHEME, APP_URL, POPUP_PAGE, resolveAppFile } from './app-protocol';
import { enableAutoStartOnFirstRun } from './auto-start';
import { createCentrexBrowser } from './centrex-browser';
import { createConnectionLog, describeFailedRequest } from './connection-log';
import { registerIpcHandlers } from './ipc-handlers';
import { readJsonFile } from './json-file';
import { createKeyphoneHelper, launchHelper, readSeedEncryption } from './keyphone-helper';
import { createMainWindow } from './main-window';
import { createPopupWindow } from './popup-window';
import { createRecordingFetch } from './recording-fetch';
import { registerRecordingFetchIpc } from './recording-fetch-ipc';
import { linkRecordingFetch } from './recording-fetch-link';
import { createRecordings } from './recordings';
import { createSecretStore } from './secret-store';
import { connectSignedUpdater } from './signed-update-source';
import { createTray } from './tray';
import { registerUpdateIpc } from './update-ipc';
import { canUpdate } from './update-signature';
import { createUpdater } from './updater';
import { browserUserAgent, plainUserAgent } from './user-agent';

import type { AutoStartHost } from './auto-start';
import type { KeyphoneHelper } from './keyphone-helper';
import type { MainWindow } from './main-window';

// electron-vite 가 개발 서버를 띄웠을 때만 넣어 준다. 설치본에는 없다.
const devServerUrl = process.env.ELECTRON_RENDERER_URL;
const appUrl = devServerUrl ?? APP_URL;
const rendererDir = join(import.meta.dirname, '../renderer');

let mainWindow: MainWindow | null = null;
let keyphoneHelper: KeyphoneHelper | null = null;
let quitting = false;

// 키폰 보조 프로그램의 자리. 설치본에는 같이 깔려 있고 Windows 에서만 돈다.
// 개발 중에는 환경변수로 가리킨 것(보조 프로그램을 흉내 내는 프로그램)을 쓴다. 없으면 키폰 연결 없이 돈다.
function keyphoneHelperFile(): string | null {
  if (!app.isPackaged) {
    return process.env['KEYPHONE_HELPER_FILE'] ?? null;
  }
  return process.platform === 'win32'
    ? join(process.resourcesPath, 'keyphone', 'KeyphoneHelper.exe')
    : null;
}

// 서버 주소와 업데이트 서명의 공개 키는 빌드할 때 넣는다(VITE_API_BASE_URL · VITE_DESK_UPDATE_PUBLIC_KEY).
const serverUrl = serverAddress(import.meta.env.VITE_API_BASE_URL);
const updatePublicKey = (import.meta.env.VITE_DESK_UPDATE_PUBLIC_KEY ?? '').trim();

// 녹취 폴더를 따로 고르지 않았을 때의 자리. Windows 가 아닌 곳(개발용)에서는 문서 폴더 아래에 둔다.
function defaultRecordingFolder(): string {
  return process.platform === 'win32'
    ? 'C:\\상담데스크\\녹취'
    : join(app.getPath('documents'), '상담데스크', '녹취');
}

// 화면 파일을 앱 전용 주소로 내준다. 화면 폴더 밖이나 없는 파일은 404 다.
function serveRenderer(): void {
  protocol.handle(APP_SCHEME, async (request) => {
    const file = resolveAppFile(request.url, rendererDir);
    if (file === null) {
      return new Response(null, { status: 404 });
    }
    try {
      return await net.fetch(pathToFileURL(file).href);
    } catch {
      return new Response(null, { status: 404 });
    }
  });
}

async function start(): Promise<void> {
  if (devServerUrl === undefined) {
    serveRenderer();
  }
  // 설치본에서는 Electron 의 기본 메뉴를 없앤다. 기본 메뉴에 딸린 단축키(Ctrl+W 창 닫기 · Ctrl+R 새로 고침 등)가
  // 화면의 단축키(Ctrl+W 탭 닫기)와 겹치고, 새로 고침은 열어 둔 통화를 날린다. 개발 중에는 개발자 도구를 쓰려고 둔다.
  if (app.isPackaged) {
    Menu.setApplicationMenu(null);
  }

  // 두 창이 같은 preload 파일을 쓴다. 어느 창인지는 preload 가 실행 인자로 알아본다.
  const preloadFile = join(import.meta.dirname, '../preload/index.cjs');
  const window = createMainWindow({
    appUrl,
    preloadFile,
    iconFile,
    stateFile: join(app.getPath('userData'), 'window-state.json'),
    isQuitting: () => quitting,
  });
  mainWindow = window;

  const popup = createPopupWindow({
    appUrl,
    url: new URL(POPUP_PAGE, appUrl).href,
    preloadFile,
    isMainHidden: window.isHidden,
  });
  window.onVisibilityChange(popup.refresh);

  const tray = createTray({
    icons: {
      idle: { normal: trayFile, double: trayDoubleFile },
      online: { normal: trayOnlineFile, double: trayOnlineDoubleFile },
      reconnecting: { normal: trayReconnectingFile, double: trayReconnectingDoubleFile },
      offline: { normal: trayOfflineFile, double: trayOfflineDoubleFile },
    },
    onOpen: window.show,
    onQuit: () => {
      app.quit();
    },
  });

  const autoStart: AutoStartHost = {
    isPackaged: app.isPackaged,
    getOpenAtLogin: () => app.getLoginItemSettings().openAtLogin,
    setOpenAtLogin: (openAtLogin) => {
      app.setLoginItemSettings({ openAtLogin });
    },
  };
  const settingsFile = join(app.getPath('userData'), 'settings.json');
  enableAutoStartOnFirstRun(autoStart, settingsFile);

  const log = createConnectionLog({ folder: join(app.getPath('userData'), 'logs') });
  log.write('server', `프로그램을 켬 ${app.getVersion()}`);
  // 화면이 서버에 보낸 요청이 닿지 못하면 화면은 "못 닿았다"는 것만 안다. 까닭(net::ERR_…)은 여기서만 보인다.
  session.defaultSession.webRequest.onErrorOccurred((details) => {
    const text = describeFailedRequest(details);
    if (text !== null) {
      log.write('server', text);
    }
  });

  // 죽은 화면이 마지막으로 알린 연결 상태가 아이콘과 알림창에 남는다. 다시 뜬 화면이 알릴 때까지 비워 둔다.
  window.onRendererGone((reason) => {
    log.write('server', `상담 창 화면이 죽어 다시 띄움 ${reason}`);
    tray.setStatus('idle');
    popup.setConnectionStatus('idle');
  });

  const recordings = createRecordings({ settingsFile, defaultFolder: defaultRecordingFolder() });
  // 센트릭스에 쌓인 녹음 파일을 이 PC 의 녹취 폴더로 받는다. 키폰에 로그인되면 같은 번호로 시작한다.
  const recordingFetch = createRecordingFetch({
    browser: createCentrexBrowser({
      title: '녹취 인증',
      userAgent: browserUserAgent(app.userAgentFallback),
      isQuitting: () => quitting,
    }),
    files: {
      has: (fileName) => recordings.find(fileName) !== null,
      incoming: recordings.incoming,
      accept: recordings.accept,
    },
    onState: (state) => {
      window.send(IPC_CHANNEL.recordingFetchState, state);
    },
    log: (text) => {
      log.write('recording', text);
    },
  });
  const recordingLink = linkRecordingFetch(recordingFetch, (text) => {
    log.write('recording', text);
  });

  const keyphone = createKeyphoneHelper({
    file: keyphoneHelperFile(),
    exists: existsSync,
    launch: launchHelper,
    onEvent: (event) => {
      recordingLink.onEvent(event);
      window.send(IPC_CHANNEL.keyphoneEvent, event);
    },
    // 고쳐 적은 것이 프로그램을 다시 켜지 않아도 다음 연결부터 먹게 그때마다 읽는다.
    seedEncryption: () => readSeedEncryption(readJsonFile(settingsFile)),
    log: (text) => {
      log.write('keyphone', text);
    },
  });
  keyphoneHelper = keyphone;

  registerIpcHandlers({
    appUrl,
    appVersion: app.getVersion(),
    // 로그인 창으로 돌아가면(로그아웃) 녹음 파일 받기도 그만둔다.
    window: {
      ...window,
      setMode: (mode) => {
        if (mode === 'login') {
          recordingLink.signedOut();
        }
        window.setMode(mode);
      },
    },
    popup,
    tray,
    refreshToken: createSecretStore(join(app.getPath('userData'), 'session.bin'), {
      isAvailable: async () => safeStorage.isAsyncEncryptionAvailable(),
      encrypt: async (text) => safeStorage.encryptStringAsync(text),
      decrypt: async (data) => {
        const { result, shouldReEncrypt } = await safeStorage.decryptStringAsync(data);
        return { text: result, reEncrypt: shouldReEncrypt };
      },
    }),
    autoStart,
    // 상담 창이 키폰에 넘기는 로그인 정보를 녹음 파일 받기가 지나가는 길에 본다.
    keyphone: {
      ...keyphone,
      send: (command) => {
        recordingLink.onCommand(command);
        keyphone.send(command);
      },
    },
    recordings,
    log,
    chooseFolder: async (current) => {
      const { canceled, filePaths } = await dialog.showOpenDialog({
        defaultPath: current,
        properties: ['openDirectory', 'createDirectory'],
      });
      return canceled ? null : (filePaths[0] ?? null);
    },
    openFolder: (folder) => {
      void shell.openPath(folder);
    },
    showFile: (file) => {
      shell.showItemInFolder(file);
    },
  });

  const updater = createUpdater({
    enabled: canUpdate(app.isPackaged, updatePublicKey),
    connect: () => connectSignedUpdater({ serverUrl, publicKey: updatePublicKey, log }),
    onState: (state) => {
      window.send(IPC_CHANNEL.updateState, state);
    },
  });
  registerUpdateIpc({ appUrl, isMainWindow: window.owns, updater });
  registerRecordingFetchIpc({ appUrl, isMainWindow: window.owns, fetch: recordingFetch });
  updater.start();

  // 알림창 화면을 못 띄워도 상담 창은 떠야 한다.
  void popup.load().catch(() => undefined);
  await window.load();
}

// 설치본의 이름이 한글이라 Electron 이 만든 프로그램 표시에 한글이 들어간다. 그대로 두면 서버가 실시간 연결을 받지 않는다.
// 창과 세션이 생기기 전에 바꿔야 모든 요청에 적용된다.
app.userAgentFallback = plainUserAgent(app.userAgentFallback, app.getVersion());

// 화면이 일반 웹 페이지처럼 출처를 갖게 한다(app://desk). 앱이 준비되기 전에 정해야 한다.
protocol.registerSchemesAsPrivileged([
  { scheme: APP_SCHEME, privileges: { standard: true, secure: true, supportFetchAPI: true } },
]);

// 한 번만 띄운다. 이미 떠 있는데 또 켜면 새로 뜬 쪽은 바로 끝나고, 먼저 뜬 쪽이 창을 앞으로 가져온다.
if (app.requestSingleInstanceLock()) {
  app.on('second-instance', () => {
    mainWindow?.show();
  });
  // macOS(개발용): 독의 아이콘을 누르면 숨겨 둔 창을 다시 보인다.
  app.on('activate', () => {
    mainWindow?.show();
  });
  app.on('before-quit', () => {
    quitting = true;
    // 키폰에서 로그아웃하고 끝내게 한다.
    keyphoneHelper?.stop();
  });

  // 파일 맨 위에서 await 로 기다리면 안 된다 — Electron 은 이 파일이 다 실행된 뒤에야 ready 를 보내서 영영 멈춘다.
  app
    .whenReady()
    .then(start)
    .catch((error: unknown) => {
      // 창을 못 띄웠으면 보이지 않는 채로 떠 있지 않게 알리고 끝낸다.
      dialog.showErrorBox(app.getName(), error instanceof Error ? error.message : String(error));
      app.exit(1);
    });
} else {
  app.quit();
}

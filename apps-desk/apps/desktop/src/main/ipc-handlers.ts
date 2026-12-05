import { ipcMain } from 'electron';

import { isLang, setLang } from '@desk/ui/i18n';

import { isConnectionStatus, isWindowMode, isWindowTheme } from '../shared/bridge';
import { IPC_CHANNEL } from '../shared/ipc';
import { isKeyphoneCommand } from '../shared/keyphone';
import { isLogEntry } from '../shared/log';
import { CONNECTION_CARD, isCallId, isPopupDismissTarget, isPopupFeed } from '../shared/popup';
import { isRecordingFileName, isRecordingQuery } from '../shared/recordings';

import { changeAutoStart, readAutoStart } from './auto-start';
import { isAppNavigation } from './navigation';

import type { PopupAction } from '../shared/popup';
import type { AutoStartHost } from './auto-start';
import type { ConnectionLog } from './connection-log';
import type { KeyphoneHelper } from './keyphone-helper';
import type { MainWindow } from './main-window';
import type { PopupWindow } from './popup-window';
import type { Recordings } from './recordings';
import type { SecretStore } from './secret-store';
import type { AppTray } from './tray';
import type { IpcMainEvent, IpcMainInvokeEvent } from 'electron';

// 화면은 녹취 폴더에서 찾고 읽기만 한다. 파일을 놓는 것은 녹음 파일 받기가 한다.
export type RecordingsForScreen = Pick<
  Recordings,
  'getFolder' | 'setFolder' | 'ensureFolder' | 'find' | 'locate' | 'read'
>;

export interface IpcHandlerOptions {
  readonly appUrl: string;
  readonly appVersion: string;
  readonly window: MainWindow;
  readonly popup: PopupWindow;
  readonly tray: AppTray;
  readonly refreshToken: SecretStore;
  readonly autoStart: AutoStartHost;
  readonly keyphone: KeyphoneHelper;
  readonly recordings: RecordingsForScreen;
  readonly log: ConnectionLog;
  // 폴더를 고르는 창. 고르지 않고 닫으면 null.
  readonly chooseFolder: (current: string) => Promise<string | null>;
  // 탐색기로 폴더를 열거나 파일이 있는 자리를 보인다.
  readonly openFolder: (folder: string) => void;
  readonly showFile: (file: string) => void;
}

// 서버가 주는 갱신 토큰은 86자다. 넉넉히 잡되, 터무니없이 긴 값이 디스크에 쓰이지는 않게 한다.
const REFRESH_TOKEN_MAX_LENGTH = 512;
// 알림창의 카드 묶음이 이보다 높을 수는 없다.
const POPUP_MAX_HEIGHT = 10_000;

// 화면이 보내는 메시지를 받는다. 화면은 격리돼 있지만 그래도 믿지 않는다:
// 보낸 프레임의 주소가 앱 화면인지 보고, 값도 정해 둔 것만 받는다.
export function registerIpcHandlers(options: IpcHandlerOptions): void {
  const { window, popup, tray, refreshToken, autoStart, keyphone, recordings, log } = options;

  function fromApp(event: IpcMainEvent | IpcMainInvokeEvent): boolean {
    const url = event.senderFrame?.url;
    return url !== undefined && isAppNavigation(url, options.appUrl);
  }
  function requireApp(event: IpcMainInvokeEvent): void {
    if (!fromApp(event)) {
      throw new Error('앱 화면이 아닌 곳에서 온 요청이다');
    }
  }

  ipcMain.handle(IPC_CHANNEL.appVersion, () => options.appVersion);
  ipcMain.on(IPC_CHANNEL.windowTheme, (event, theme: unknown) => {
    if (fromApp(event) && isWindowTheme(theme)) {
      window.setTheme(theme);
    }
  });
  ipcMain.on(IPC_CHANNEL.language, (event, lang: unknown) => {
    if (fromApp(event) && isLang(lang)) {
      setLang(lang);
    }
  });
  ipcMain.on(IPC_CHANNEL.windowMode, (event, mode: unknown) => {
    if (fromApp(event) && isWindowMode(mode)) {
      window.setMode(mode);
    }
  });
  ipcMain.on(IPC_CHANNEL.connectionStatus, (event, status: unknown) => {
    if (fromApp(event) && isConnectionStatus(status)) {
      tray.setStatus(status);
      popup.setConnectionStatus(status);
    }
  });

  // 알림창에 보일 카드는 상담 창만 넘길 수 있다.
  ipcMain.on(IPC_CHANNEL.popupFeed, (event, feed: unknown) => {
    if (fromApp(event) && window.owns(event.sender) && isPopupFeed(feed)) {
      popup.setFeed(feed);
    }
  });

  // 키폰 보조 프로그램은 상담 창만 부린다.
  function fromMain(event: IpcMainEvent): boolean {
    return fromApp(event) && window.owns(event.sender);
  }
  ipcMain.on(IPC_CHANNEL.keyphoneStart, (event) => {
    if (fromMain(event)) {
      keyphone.start();
    }
  });
  ipcMain.on(IPC_CHANNEL.keyphoneStop, (event) => {
    if (fromMain(event)) {
      keyphone.stop();
    }
  });
  ipcMain.on(IPC_CHANNEL.keyphoneSend, (event, command: unknown) => {
    if (fromMain(event) && isKeyphoneCommand(command)) {
      keyphone.send(command);
    }
  });

  // 연결 기록도 상담 창만 남기고 연다.
  ipcMain.on(IPC_CHANNEL.logWrite, (event, entry: unknown) => {
    if (fromMain(event) && isLogEntry(entry)) {
      log.write(entry.area, entry.text);
    }
  });
  ipcMain.on(IPC_CHANNEL.logFolderOpen, (event) => {
    if (fromMain(event)) {
      options.openFolder(log.ensureFolder());
    }
  });

  // 아래는 알림창만 보낼 수 있다.
  function fromPopup(event: IpcMainEvent | IpcMainInvokeEvent): boolean {
    return fromApp(event) && popup.owns(event.sender);
  }
  function tellMain(action: PopupAction): void {
    window.send(IPC_CHANNEL.popupAction, action);
  }
  ipcMain.handle(IPC_CHANNEL.popupGetState, (event) => {
    if (!fromPopup(event)) {
      throw new Error('알림창이 아닌 곳에서 온 요청이다');
    }
    return popup.getState();
  });
  ipcMain.on(IPC_CHANNEL.popupOpen, (event, callId: unknown) => {
    if (fromPopup(event) && (callId === null || isCallId(callId))) {
      window.show();
      tellMain({ type: 'open', callId });
    }
  });
  ipcMain.on(IPC_CHANNEL.popupDismiss, (event, target: unknown) => {
    if (!fromPopup(event) || !isPopupDismissTarget(target)) {
      return;
    }
    if (target === CONNECTION_CARD) {
      popup.dismissConnection();
    } else {
      tellMain({ type: 'close', callId: target });
    }
  });
  ipcMain.on(IPC_CHANNEL.popupRetry, (event) => {
    if (fromPopup(event)) {
      tellMain({ type: 'retry' });
    }
  });
  ipcMain.on(IPC_CHANNEL.popupResize, (event, height: unknown) => {
    if (
      fromPopup(event) &&
      typeof height === 'number' &&
      height >= 0 &&
      height <= POPUP_MAX_HEIGHT
    ) {
      popup.resize(Math.ceil(height));
    }
  });
  ipcMain.on(IPC_CHANNEL.popupHover, (event, inside: unknown) => {
    if (fromPopup(event) && typeof inside === 'boolean') {
      popup.setHover(inside);
    }
  });

  // 로그인 정보(갱신 토큰) 파일을 쓰거나 지우지 못한 까닭을 연결 기록에 남기고 그대로 올린다(백신이 파일을 붙잡음 · 디스크 가득 등).
  // 화면 쪽은 로그인을 이어 가되, 못 쓴 채로 남은 옛 토큰이 다음에 켤 때 쓰이지 않게 지운다.
  async function keeping(what: string, action: () => Promise<void>): Promise<void> {
    try {
      await action();
    } catch (error) {
      const code =
        error instanceof Error && 'code' in error && typeof error.code === 'string'
          ? error.code
          : '';
      log.write('server', `이 PC 에 로그인 정보 ${what} 실패 ${code}`.trimEnd());
      throw error;
    }
  }

  ipcMain.handle(IPC_CHANNEL.refreshTokenLoad, async (event) => {
    requireApp(event);
    return refreshToken.load();
  });
  ipcMain.handle(IPC_CHANNEL.refreshTokenSave, async (event, value: unknown) => {
    requireApp(event);
    if (typeof value !== 'string' || value === '' || value.length > REFRESH_TOKEN_MAX_LENGTH) {
      throw new TypeError('갱신 토큰의 모양이 다르다');
    }
    await keeping('저장', async () => refreshToken.save(value));
  });
  ipcMain.handle(IPC_CHANNEL.refreshTokenClear, async (event) => {
    requireApp(event);
    await keeping('삭제', async () => {
      refreshToken.clear();
      return Promise.resolve();
    });
  });

  // 녹취 폴더는 상담 창만 만진다. 파일은 이름으로만 가리킨다 — 경로를 받으면 폴더 밖의 파일을 읽어 줄 수 있다.
  function requireMain(event: IpcMainInvokeEvent): void {
    requireApp(event);
    if (!window.owns(event.sender)) {
      throw new Error('상담 창이 아닌 곳에서 온 요청이다');
    }
  }
  ipcMain.handle(IPC_CHANNEL.recordingFolderGet, (event) => {
    requireMain(event);
    return recordings.getFolder();
  });
  ipcMain.handle(IPC_CHANNEL.recordingFolderChoose, async (event) => {
    requireMain(event);
    const chosen = await options.chooseFolder(recordings.getFolder());
    if (chosen !== null) {
      recordings.setFolder(chosen);
    }
    return recordings.getFolder();
  });
  ipcMain.on(IPC_CHANNEL.recordingFolderOpen, (event, fileName: unknown) => {
    if (!fromMain(event)) {
      return;
    }
    const file = isRecordingFileName(fileName) ? recordings.find(fileName) : null;
    if (file === null) {
      options.openFolder(recordings.ensureFolder());
    } else {
      options.showFile(file);
    }
  });
  ipcMain.handle(IPC_CHANNEL.recordingHas, (event, fileName: unknown) => {
    requireMain(event);
    return isRecordingFileName(fileName) && recordings.find(fileName) !== null;
  });
  ipcMain.handle(IPC_CHANNEL.recordingLocate, (event, query: unknown) => {
    requireMain(event);
    return isRecordingQuery(query) ? recordings.locate(query) : null;
  });
  ipcMain.handle(IPC_CHANNEL.recordingRead, (event, fileName: unknown) => {
    requireMain(event);
    return isRecordingFileName(fileName) ? recordings.read(fileName) : null;
  });

  ipcMain.handle(IPC_CHANNEL.autoStartGet, (event) => {
    requireApp(event);
    return readAutoStart(autoStart);
  });
  ipcMain.handle(IPC_CHANNEL.autoStartSet, (event, enabled: unknown) => {
    requireApp(event);
    if (typeof enabled !== 'boolean') {
      throw new TypeError('자동 실행 값은 참 · 거짓이어야 한다');
    }
    return changeAutoStart(autoStart, enabled);
  });
}

import { contextBridge, ipcRenderer } from 'electron';

import { IPC_CHANNEL, POPUP_WINDOW_ARGUMENT } from '../shared/ipc';
import { toKeyphoneEvent } from '../shared/keyphone';
import { isPopupAction, isPopupState } from '../shared/popup';
import { isRecordingFetchState, NO_RECORDING_FETCH } from '../shared/recording-fetch';
import { isUpdateState, NO_UPDATE } from '../shared/update';

import type { AutoStartState, DesktopBridge } from '../shared/bridge';
import type { PopupBridge } from '../shared/popup';

// main 이 준 값을 그대로 믿지 않고 모양을 본다. 화면은 여기서 걸러진 값만 받는다.
function asAutoStartState(value: unknown): AutoStartState {
  if (typeof value === 'object' && value !== null && 'available' in value && 'enabled' in value) {
    return { available: value.available === true, enabled: value.enabled === true };
  }
  throw new TypeError('자동 실행 상태의 모양이 다르다');
}

function asText(value: unknown): string {
  if (typeof value !== 'string') {
    throw new TypeError('글자가 아니다');
  }
  return value;
}

// main 이 보내는 것을 듣는다. 모양이 맞는 것만 넘기고, 돌려준 함수를 부르면 그만 듣는다.
function listen<Value>(
  channel: string,
  isValue: (value: unknown) => value is Value,
  listener: (value: Value) => void,
): () => void {
  const handler = (_event: unknown, value: unknown): void => {
    if (isValue(value)) {
      listener(value);
    }
  };
  ipcRenderer.on(channel, handler);
  return () => {
    ipcRenderer.off(channel, handler);
  };
}

const desktop: DesktopBridge = {
  platform: process.platform,
  getAppVersion: async () => {
    const version: unknown = await ipcRenderer.invoke(IPC_CHANNEL.appVersion);
    if (typeof version !== 'string') {
      throw new TypeError('앱 버전이 문자열이 아니다');
    }
    return version;
  },
  setWindowTheme: (theme) => {
    ipcRenderer.send(IPC_CHANNEL.windowTheme, theme);
  },
  setLanguage: (lang) => {
    ipcRenderer.send(IPC_CHANNEL.language, lang);
  },
  setWindowMode: (mode) => {
    ipcRenderer.send(IPC_CHANNEL.windowMode, mode);
  },
  setConnectionStatus: (status) => {
    ipcRenderer.send(IPC_CHANNEL.connectionStatus, status);
  },
  loadRefreshToken: async () => {
    const token: unknown = await ipcRenderer.invoke(IPC_CHANNEL.refreshTokenLoad);
    return typeof token === 'string' && token !== '' ? token : null;
  },
  saveRefreshToken: async (refreshToken) => {
    await ipcRenderer.invoke(IPC_CHANNEL.refreshTokenSave, refreshToken);
  },
  clearRefreshToken: async () => {
    await ipcRenderer.invoke(IPC_CHANNEL.refreshTokenClear);
  },
  getAutoStart: async () => asAutoStartState(await ipcRenderer.invoke(IPC_CHANNEL.autoStartGet)),
  setAutoStart: async (enabled) =>
    asAutoStartState(await ipcRenderer.invoke(IPC_CHANNEL.autoStartSet, enabled)),
  showPopups: (feed) => {
    ipcRenderer.send(IPC_CHANNEL.popupFeed, feed);
  },
  onPopupAction: (listener) => listen(IPC_CHANNEL.popupAction, isPopupAction, listener),
  startKeyphone: () => {
    ipcRenderer.send(IPC_CHANNEL.keyphoneStart);
  },
  stopKeyphone: () => {
    ipcRenderer.send(IPC_CHANNEL.keyphoneStop);
  },
  sendKeyphone: (command) => {
    ipcRenderer.send(IPC_CHANNEL.keyphoneSend, command);
  },
  getRecordingFolder: async () => asText(await ipcRenderer.invoke(IPC_CHANNEL.recordingFolderGet)),
  chooseRecordingFolder: async () =>
    asText(await ipcRenderer.invoke(IPC_CHANNEL.recordingFolderChoose)),
  openRecordingFolder: (fileName) => {
    ipcRenderer.send(IPC_CHANNEL.recordingFolderOpen, fileName);
  },
  hasRecording: async (fileName) =>
    (await ipcRenderer.invoke(IPC_CHANNEL.recordingHas, fileName)) === true,
  locateRecording: async (query) => {
    const fileName: unknown = await ipcRenderer.invoke(IPC_CHANNEL.recordingLocate, query);
    return typeof fileName === 'string' && fileName !== '' ? fileName : null;
  },
  readRecording: async (fileName) => {
    const bytes: unknown = await ipcRenderer.invoke(IPC_CHANNEL.recordingRead, fileName);
    return bytes instanceof Uint8Array ? bytes : null;
  },
  getRecordingFetch: async () => {
    const state: unknown = await ipcRenderer.invoke(IPC_CHANNEL.recordingFetchGet);
    return isRecordingFetchState(state) ? state : NO_RECORDING_FETCH;
  },
  onRecordingFetch: (listener) =>
    listen(IPC_CHANNEL.recordingFetchState, isRecordingFetchState, listener),
  resumeRecordingFetch: () => {
    ipcRenderer.send(IPC_CHANNEL.recordingFetchResume);
  },
  writeLog: (entry) => {
    ipcRenderer.send(IPC_CHANNEL.logWrite, entry);
  },
  openLogFolder: () => {
    ipcRenderer.send(IPC_CHANNEL.logFolderOpen);
  },
  getUpdateState: async () => {
    const state: unknown = await ipcRenderer.invoke(IPC_CHANNEL.updateGet);
    return isUpdateState(state) ? state : NO_UPDATE;
  },
  onUpdateState: (listener) => listen(IPC_CHANNEL.updateState, isUpdateState, listener),
  installUpdate: () => {
    ipcRenderer.send(IPC_CHANNEL.updateInstall);
  },
  onKeyphoneEvent: (listener) => {
    // 받은 값을 그대로 넘기지 않고 정해 둔 모양으로 옮겨 적은 것만 넘긴다.
    const handler = (_event: unknown, value: unknown): void => {
      const event = toKeyphoneEvent(value);
      if (event !== null) {
        listener(event);
      }
    };
    ipcRenderer.on(IPC_CHANNEL.keyphoneEvent, handler);
    return () => {
      ipcRenderer.off(IPC_CHANNEL.keyphoneEvent, handler);
    };
  },
};

// 울림 알림창이 쓰는 것. 알림창은 서버도, 보관해 둔 토큰도 만지지 못한다.
const popup: PopupBridge = {
  getState: async () => {
    const state: unknown = await ipcRenderer.invoke(IPC_CHANNEL.popupGetState);
    if (!isPopupState(state)) {
      throw new TypeError('알림창에 보일 것의 모양이 다르다');
    }
    return state;
  },
  onState: (listener) => listen(IPC_CHANNEL.popupState, isPopupState, listener),
  open: (callId) => {
    ipcRenderer.send(IPC_CHANNEL.popupOpen, callId);
  },
  dismiss: (target) => {
    ipcRenderer.send(IPC_CHANNEL.popupDismiss, target);
  },
  retry: () => {
    ipcRenderer.send(IPC_CHANNEL.popupRetry);
  },
  resize: (height) => {
    ipcRenderer.send(IPC_CHANNEL.popupResize, height);
  },
  setHover: (inside) => {
    ipcRenderer.send(IPC_CHANNEL.popupHover, inside);
  },
};

// 창마다 제 것만 연다. 알림창 화면에는 window.desktop 이 없고, 상담 창 화면에는 window.popup 이 없다.
if (process.argv.includes(POPUP_WINDOW_ARGUMENT)) {
  contextBridge.exposeInMainWorld('popup', popup);
} else {
  contextBridge.exposeInMainWorld('desktop', desktop);
}

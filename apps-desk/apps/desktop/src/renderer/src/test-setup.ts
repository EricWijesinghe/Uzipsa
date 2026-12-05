import '@testing-library/jest-dom/vitest';

import { cleanup } from '@testing-library/react';
import { afterEach, beforeEach, vi } from 'vitest';

import { runTestCleanups } from './test-cleanup';

import type { DesktopBridge } from '../../shared/bridge';
import type { KeyphoneEvent } from '../../shared/keyphone';

// 테스트 환경(jsdom)에는 창 밖 기능이 없다. 화면이 부르는 것만 흉내 내고, 부른 내용은 테스트가 들여다본다.
export const desktop = {
  platform: 'win32',
  getAppVersion: vi.fn<DesktopBridge['getAppVersion']>(),
  setWindowTheme: vi.fn<DesktopBridge['setWindowTheme']>(),
  setLanguage: vi.fn<DesktopBridge['setLanguage']>(),
  setWindowMode: vi.fn<DesktopBridge['setWindowMode']>(),
  setConnectionStatus: vi.fn<DesktopBridge['setConnectionStatus']>(),
  loadRefreshToken: vi.fn<DesktopBridge['loadRefreshToken']>(),
  saveRefreshToken: vi.fn<DesktopBridge['saveRefreshToken']>(),
  clearRefreshToken: vi.fn<DesktopBridge['clearRefreshToken']>(),
  getAutoStart: vi.fn<DesktopBridge['getAutoStart']>(),
  setAutoStart: vi.fn<DesktopBridge['setAutoStart']>(),
  showPopups: vi.fn<DesktopBridge['showPopups']>(),
  onPopupAction: vi.fn<DesktopBridge['onPopupAction']>(),
  startKeyphone: vi.fn<DesktopBridge['startKeyphone']>(),
  stopKeyphone: vi.fn<DesktopBridge['stopKeyphone']>(),
  sendKeyphone: vi.fn<DesktopBridge['sendKeyphone']>(),
  onKeyphoneEvent: vi.fn<DesktopBridge['onKeyphoneEvent']>(),
  getRecordingFolder: vi.fn<DesktopBridge['getRecordingFolder']>(),
  chooseRecordingFolder: vi.fn<DesktopBridge['chooseRecordingFolder']>(),
  openRecordingFolder: vi.fn<DesktopBridge['openRecordingFolder']>(),
  hasRecording: vi.fn<DesktopBridge['hasRecording']>(),
  locateRecording: vi.fn<DesktopBridge['locateRecording']>(),
  readRecording: vi.fn<DesktopBridge['readRecording']>(),
  writeLog: vi.fn<DesktopBridge['writeLog']>(),
  openLogFolder: vi.fn<DesktopBridge['openLogFolder']>(),
  getRecordingFetch: vi.fn<DesktopBridge['getRecordingFetch']>(),
  onRecordingFetch: vi.fn<DesktopBridge['onRecordingFetch']>(),
  resumeRecordingFetch: vi.fn<DesktopBridge['resumeRecordingFetch']>(),
  getUpdateState: vi.fn<DesktopBridge['getUpdateState']>(),
  onUpdateState: vi.fn<DesktopBridge['onUpdateState']>(),
  installUpdate: vi.fn<DesktopBridge['installUpdate']>(),
} satisfies DesktopBridge;

export const RECORDING_FOLDER = 'C:\\상담데스크\\녹취';

let keyphoneListener: (event: KeyphoneEvent) => void = () => undefined;

// 테스트가 키폰 보조 프로그램인 척 알린다(받았다 · 끝났다 · 끊겼다).
export function tellKeyphone(event: KeyphoneEvent): void {
  keyphoneListener(event);
}

// jsdom 은 매체 조건(prefers-color-scheme 등)을 계산하지 않는다. 시스템이 밝은 테마인 것으로 답한다.
function matchMedia(
  query: string,
): Pick<MediaQueryList, 'matches' | 'media' | 'addEventListener' | 'removeEventListener'> {
  return {
    matches: false,
    media: query,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
  };
}

beforeEach(() => {
  desktop.getAppVersion.mockResolvedValue('1.2.3');
  desktop.loadRefreshToken.mockResolvedValue(null);
  desktop.saveRefreshToken.mockResolvedValue();
  desktop.clearRefreshToken.mockResolvedValue();
  // 설치본처럼: 자동 실행을 바꿀 수 있고 켜져 있다.
  desktop.getAutoStart.mockResolvedValue({ available: true, enabled: true });
  desktop.setAutoStart.mockImplementation(async (enabled) =>
    Promise.resolve({ available: true, enabled }),
  );
  desktop.onPopupAction.mockReturnValue(() => undefined);
  // 키폰 보조 프로그램은 탈 없이 도는 것으로 흉내 낸다: 띄우면 바로 뜨고, 로그인하라면 바로 되고, 녹음하라면 바로 된다.
  // 다른 경우는 테스트가 startKeyphone · sendKeyphone 을 바꿔 끼워 만든다.
  desktop.onKeyphoneEvent.mockImplementation((listener) => {
    keyphoneListener = listener;
    return () => undefined;
  });
  desktop.startKeyphone.mockImplementation(() => {
    tellKeyphone({ type: 'ready', available: true });
  });
  desktop.sendKeyphone.mockImplementation((command) => {
    tellKeyphone(
      command.type === 'login'
        ? { type: 'login', ok: true, exten: '3882' }
        : { type: 'record', ok: true },
    );
  });
  // 녹취 폴더는 처음 그대로이고 비어 있다.
  desktop.getRecordingFolder.mockResolvedValue(RECORDING_FOLDER);
  desktop.chooseRecordingFolder.mockResolvedValue(RECORDING_FOLDER);
  desktop.hasRecording.mockResolvedValue(false);
  desktop.locateRecording.mockResolvedValue(null);
  desktop.readRecording.mockResolvedValue(null);
  // 녹음 파일은 받고 있지 않다(키폰에 붙기 전의 모습).
  desktop.getRecordingFetch.mockResolvedValue({ phase: 'idle' });
  desktop.onRecordingFetch.mockReturnValue(() => undefined);
  // 새 버전은 없다.
  desktop.getUpdateState.mockResolvedValue({ phase: 'idle' });
  desktop.onUpdateState.mockReturnValue(() => undefined);
  vi.stubGlobal('desktop', desktop);
  // React 에게 테스트 중이라고 알린다. 알리지 않으면 act 로 감싼 갱신이 그 자리에서 화면에 반영된다는 보장이 없다.
  // Testing Library 는 전역 beforeAll 이 있어야 스스로 알리는데, 여기서는 전역 훅을 쓰지 않는다.
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('matchMedia', matchMedia);
  // jsdom 에는 포인터를 붙잡는 기능이 없다. 선을 끄는 코드가 부르기만 하면 된다.
  Element.prototype.setPointerCapture = () => undefined;
  Element.prototype.releasePointerCapture = () => undefined;
});

// 전역 afterEach 를 쓰지 않아서 Testing Library 가 스스로 화면을 치우지 못한다. 직접 치운다.
afterEach(() => {
  cleanup();
  runTestCleanups();
  vi.resetAllMocks();
  vi.unstubAllGlobals();
  window.localStorage.clear();
  document.documentElement.removeAttribute('data-theme');
});

import { readJsonFile, writeJsonFile } from './json-file';

import type { AutoStartState } from '../shared/bridge';

export interface AutoStartHost {
  // 설치본인가. 개발 중에는 Electron 실행 파일이 시작 프로그램에 올라가지 않게 건드리지 않는다.
  readonly isPackaged: boolean;
  readonly getOpenAtLogin: () => boolean;
  readonly setOpenAtLogin: (openAtLogin: boolean) => void;
}

// 설치하고 처음 켰을 때 한 번만 "Windows 를 켤 때 자동 실행"을 켠다.
// 켤 때마다 다시 켜면, 사용자가 설정 화면이나 Windows 에서 꺼 둔 것을 매번 되돌리게 된다.
export function enableAutoStartOnFirstRun(host: AutoStartHost, settingsFile: string): boolean {
  if (!host.isPackaged) {
    return false;
  }
  const saved = readJsonFile(settingsFile);
  const settings: Readonly<Record<string, unknown>> =
    typeof saved === 'object' && saved !== null ? { ...saved } : {};
  if (settings['autoStartInitialized'] === true) {
    return false;
  }
  host.setOpenAtLogin(true);
  writeJsonFile(settingsFile, { ...settings, autoStartInitialized: true });
  return true;
}

export function readAutoStart(host: AutoStartHost): AutoStartState {
  return { available: host.isPackaged, enabled: host.isPackaged && host.getOpenAtLogin() };
}

// 설정 화면의 스위치. 바꾼 뒤 운영체제에 실제로 남은 값을 돌려준다.
export function changeAutoStart(host: AutoStartHost, enabled: boolean): AutoStartState {
  if (host.isPackaged) {
    host.setOpenAtLogin(enabled);
  }
  return readAutoStart(host);
}

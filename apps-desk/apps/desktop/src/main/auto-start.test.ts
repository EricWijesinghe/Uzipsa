import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { changeAutoStart, enableAutoStartOnFirstRun, readAutoStart } from './auto-start';

import type { AutoStartHost } from './auto-start';

describe('Windows 를 켤 때 자동 실행', () => {
  let directory = '';
  let settingsFile = '';

  beforeEach(() => {
    directory = mkdtempSync(join(tmpdir(), 'desk-settings-'));
    settingsFile = join(directory, 'nested', 'settings.json');
  });

  afterEach(() => {
    rmSync(directory, { recursive: true, force: true });
  });

  it('설치하고 처음 켰을 때 자동 실행을 켜고, 켰다는 것을 적어 둔다', () => {
    const setOpenAtLogin = vi.fn<(openAtLogin: boolean) => void>();

    expect(
      enableAutoStartOnFirstRun(
        { isPackaged: true, getOpenAtLogin: () => false, setOpenAtLogin },
        settingsFile,
      ),
    ).toBe(true);

    expect(setOpenAtLogin).toHaveBeenCalledExactlyOnceWith(true);
    expect(JSON.parse(readFileSync(settingsFile, 'utf8'))).toStrictEqual({
      autoStartInitialized: true,
    });
  });

  it('두 번째부터는 건드리지 않는다 — 사용자가 꺼 둔 것을 되돌리지 않는다', () => {
    const setOpenAtLogin = vi.fn<(openAtLogin: boolean) => void>();
    enableAutoStartOnFirstRun(
      { isPackaged: true, getOpenAtLogin: () => false, setOpenAtLogin },
      settingsFile,
    );

    expect(
      enableAutoStartOnFirstRun(
        { isPackaged: true, getOpenAtLogin: () => false, setOpenAtLogin },
        settingsFile,
      ),
    ).toBe(false);

    expect(setOpenAtLogin).toHaveBeenCalledTimes(1);
  });

  it('개발 중에는 켜지 않고 적어 두지도 않는다', () => {
    const setOpenAtLogin = vi.fn<(openAtLogin: boolean) => void>();

    expect(
      enableAutoStartOnFirstRun(
        { isPackaged: false, getOpenAtLogin: () => false, setOpenAtLogin },
        settingsFile,
      ),
    ).toBe(false);

    expect(setOpenAtLogin).not.toHaveBeenCalled();
    expect(() => readFileSync(settingsFile, 'utf8')).toThrow(/ENOENT/);
  });

  it('설정 파일의 다른 값은 그대로 둔다. 파일이 깨져 있어도 처음 켠 것으로 본다', () => {
    const setOpenAtLogin = vi.fn<(openAtLogin: boolean) => void>();
    const flat = join(directory, 'settings.json');
    writeFileSync(flat, JSON.stringify({ other: 1 }));
    const broken = join(directory, 'broken.json');
    writeFileSync(broken, '{ not json');

    enableAutoStartOnFirstRun(
      { isPackaged: true, getOpenAtLogin: () => false, setOpenAtLogin },
      flat,
    );
    enableAutoStartOnFirstRun(
      { isPackaged: true, getOpenAtLogin: () => false, setOpenAtLogin },
      broken,
    );

    expect(JSON.parse(readFileSync(flat, 'utf8'))).toStrictEqual({
      other: 1,
      autoStartInitialized: true,
    });
    expect(setOpenAtLogin).toHaveBeenCalledTimes(2);
  });
});

// 운영체제의 시작 프로그램 설정을 흉내 낸다.
function fakeHost(
  isPackaged: boolean,
  initial: boolean,
): AutoStartHost & { readonly value: () => boolean } {
  let openAtLogin = initial;
  return {
    isPackaged,
    getOpenAtLogin: () => openAtLogin,
    setOpenAtLogin: (next) => {
      openAtLogin = next;
    },
    value: () => openAtLogin,
  };
}

describe('설정 화면의 자동 실행 스위치', () => {
  it('설치본에서는 지금 값을 읽고, 바꾸면 운영체제에 남은 값을 돌려준다', () => {
    const host = fakeHost(true, true);

    expect(readAutoStart(host)).toStrictEqual({ available: true, enabled: true });
    expect(changeAutoStart(host, false)).toStrictEqual({ available: true, enabled: false });
    expect(host.value()).toBe(false);
    expect(changeAutoStart(host, true)).toStrictEqual({ available: true, enabled: true });
  });

  it('개발 중에는 바꿀 수 없고 꺼진 것으로 보인다', () => {
    const host = fakeHost(false, true);

    expect(readAutoStart(host)).toStrictEqual({ available: false, enabled: false });
    expect(changeAutoStart(host, true)).toStrictEqual({ available: false, enabled: false });
    expect(host.value()).toBe(true);
  });
});

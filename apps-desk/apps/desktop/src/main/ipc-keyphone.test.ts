import { beforeEach, describe, expect, it, vi } from 'vitest';

import { IPC_CHANNEL } from '../shared/ipc';

import { registerIpcHandlers } from './ipc-handlers';

import type { ConnectionLog } from './connection-log';
import type { KeyphoneHelper } from './keyphone-helper';

type Listener = (event: unknown, ...args: unknown[]) => unknown;

const registry = vi.hoisted(() => ({
  listeners: new Map<string, (event: unknown, ...args: unknown[]) => unknown>(),
}));

vi.mock('electron', () => ({
  ipcMain: {
    on: (channel: string, listener: Listener): void => {
      registry.listeners.set(channel, listener);
    },
    handle: (): void => undefined,
  },
}));

const APP_URL = 'app://desk/index.html';
const MAIN_ID = 1;
const POPUP_ID = 2;
// 메시지를 보낸 화면: 상담 창, 알림창, 그리고 앱 화면이 아닌 곳.
const FROM_MAIN = { senderFrame: { url: 'app://desk/index.html#/' }, sender: { id: MAIN_ID } };
const FROM_POPUP = { senderFrame: { url: 'app://desk/popup.html' }, sender: { id: POPUP_ID } };
const FROM_OUTSIDE = { senderFrame: { url: 'https://example.test/' }, sender: { id: MAIN_ID } };

const LOGIN = { type: 'login', id: '07012340002', password: 'centrex-pass1' };

const keyphone = {
  start: vi.fn<KeyphoneHelper['start']>(),
  send: vi.fn<KeyphoneHelper['send']>(),
  stop: vi.fn<KeyphoneHelper['stop']>(),
} satisfies KeyphoneHelper;

const LOG_FOLDER = 'C:\\Users\\desk\\AppData\\Roaming\\desk\\logs';
const log = {
  write: vi.fn<ConnectionLog['write']>(),
  ensureFolder: vi.fn<ConnectionLog['ensureFolder']>(),
} satisfies ConnectionLog;
const openFolder = vi.fn<(folder: string) => void>();

function send(channel: string, event: unknown, ...args: unknown[]): void {
  const listener = registry.listeners.get(channel);
  if (listener === undefined) {
    throw new Error(`${channel} 을 듣는 곳이 없다`);
  }
  listener(event, ...args);
}

function register(): void {
  vi.resetAllMocks();
  registry.listeners.clear();
  log.ensureFolder.mockReturnValue(LOG_FOLDER);
  registerIpcHandlers({
    appUrl: APP_URL,
    appVersion: '1.2.3',
    window: {
      owns: ({ id }) => id === MAIN_ID,
      show: vi.fn(),
      isHidden: () => false,
      onVisibilityChange: vi.fn(),
      send: vi.fn(),
      onRendererGone: vi.fn(),
      setTheme: vi.fn(),
      setMode: vi.fn(),
      load: vi.fn(),
    },
    popup: {
      owns: ({ id }) => id === POPUP_ID,
      getState: vi.fn(),
      setFeed: vi.fn(),
      setConnectionStatus: vi.fn(),
      refresh: vi.fn(),
      dismissConnection: vi.fn(),
      resize: vi.fn(),
      setHover: vi.fn(),
      load: vi.fn(),
    },
    tray: { setStatus: vi.fn() },
    refreshToken: { load: vi.fn(), save: vi.fn(), clear: vi.fn() },
    autoStart: { isPackaged: true, getOpenAtLogin: () => true, setOpenAtLogin: vi.fn() },
    keyphone,
    recordings: {
      getFolder: vi.fn(),
      setFolder: vi.fn(),
      ensureFolder: vi.fn(),
      find: vi.fn(),
      locate: vi.fn(),
      read: vi.fn(),
    },
    log,
    chooseFolder: vi.fn(),
    openFolder,
    showFile: vi.fn(),
  });
}

describe('키폰 보조 프로그램을 부리는 메시지', () => {
  beforeEach(register);

  it('상담 창이 시키면 띄우고, 로그인 · 녹음 시작 명령을 넘기고, 끈다', () => {
    send(IPC_CHANNEL.keyphoneStart, FROM_MAIN);
    send(IPC_CHANNEL.keyphoneSend, FROM_MAIN, LOGIN);
    send(IPC_CHANNEL.keyphoneSend, FROM_MAIN, { type: 'startRecord' });
    send(IPC_CHANNEL.keyphoneStop, FROM_MAIN);

    expect(keyphone.start).toHaveBeenCalledOnce();
    expect(keyphone.send.mock.calls).toStrictEqual([[LOGIN], [{ type: 'startRecord' }]]);
    expect(keyphone.stop).toHaveBeenCalledOnce();
  });

  it('알림창이나 앱 화면이 아닌 곳에서 온 것은 듣지 않는다', () => {
    for (const from of [FROM_POPUP, FROM_OUTSIDE]) {
      send(IPC_CHANNEL.keyphoneStart, from);
      send(IPC_CHANNEL.keyphoneSend, from, LOGIN);
      send(IPC_CHANNEL.keyphoneStop, from);
    }

    expect(keyphone.start).not.toHaveBeenCalled();
    expect(keyphone.send).not.toHaveBeenCalled();
    expect(keyphone.stop).not.toHaveBeenCalled();
  });

  it('정해 둔 모양이 아닌 명령은 넘기지 않는다', () => {
    for (const command of [
      { type: 'login', id: '07012340002' },
      { type: 'quit' },
      { type: 'stopRecord' },
      'login',
      null,
      undefined,
    ]) {
      send(IPC_CHANNEL.keyphoneSend, FROM_MAIN, command);
    }

    expect(keyphone.send).not.toHaveBeenCalled();
  });
});

describe('연결 기록을 남기는 메시지', () => {
  beforeEach(register);

  it('상담 창이 넘긴 줄을 남긴다', () => {
    send(IPC_CHANNEL.logWrite, FROM_MAIN, { area: 'server', text: '실시간 연결 붙음' });
    send(IPC_CHANNEL.logWrite, FROM_MAIN, { area: 'keyphone', text: '시한 안에 붙지 못함' });

    expect(log.write.mock.calls).toStrictEqual([
      ['server', '실시간 연결 붙음'],
      ['keyphone', '시한 안에 붙지 못함'],
    ]);
  });

  it('정해 둔 모양이 아닌 것은 남기지 않는다', () => {
    for (const entry of [
      { area: 'calls', text: '통화' },
      { area: 'server' },
      { area: 'server', text: '' },
      { area: 'server', text: 'x'.repeat(2001) },
      { area: 'server', text: 1 },
      '실시간 연결 붙음',
      null,
    ]) {
      send(IPC_CHANNEL.logWrite, FROM_MAIN, entry);
    }

    expect(log.write).not.toHaveBeenCalled();
  });

  it('상담 창이 시키면 기록 폴더를 연다. 없으면 만들어서 연다', () => {
    send(IPC_CHANNEL.logFolderOpen, FROM_MAIN);

    expect(log.ensureFolder).toHaveBeenCalledOnce();
    expect(openFolder).toHaveBeenCalledExactlyOnceWith(LOG_FOLDER);
  });

  it('알림창이나 앱 화면이 아닌 곳에서 온 것은 듣지 않는다', () => {
    for (const from of [FROM_POPUP, FROM_OUTSIDE]) {
      send(IPC_CHANNEL.logWrite, from, { area: 'server', text: '실시간 연결 붙음' });
      send(IPC_CHANNEL.logFolderOpen, from);
    }

    expect(log.write).not.toHaveBeenCalled();
    expect(openFolder).not.toHaveBeenCalled();
  });
});

import { beforeEach, describe, expect, it, vi } from 'vitest';

import { IPC_CHANNEL } from '../shared/ipc';

import { registerIpcHandlers } from './ipc-handlers';

import type { RecordingsForScreen } from './ipc-handlers';
import type { Recordings } from './recordings';

type Handler = (event: unknown, ...args: unknown[]) => unknown;

const registry = vi.hoisted(() => ({
  listeners: new Map<string, (event: unknown, ...args: unknown[]) => unknown>(),
  handlers: new Map<string, (event: unknown, ...args: unknown[]) => unknown>(),
}));

vi.mock('electron', () => ({
  ipcMain: {
    on: (channel: string, listener: Handler): void => {
      registry.listeners.set(channel, listener);
    },
    handle: (channel: string, handler: Handler): void => {
      registry.handlers.set(channel, handler);
    },
  },
}));

const APP_URL = 'app://desk/index.html';
const MAIN_ID = 1;
const POPUP_ID = 2;
const FROM_MAIN = { senderFrame: { url: 'app://desk/index.html#/' }, sender: { id: MAIN_ID } };
const FROM_POPUP = { senderFrame: { url: 'app://desk/popup.html' }, sender: { id: POPUP_ID } };
const FROM_OUTSIDE = { senderFrame: { url: 'https://example.test/' }, sender: { id: MAIN_ID } };

const FOLDER = 'C:\\상담데스크\\녹취';
const FILE = '3882-01012345678_20261113133731_mix.wav';
const PATH = `${FOLDER}\\2026\\202611\\20261113\\${FILE}`;
const QUERY = { exten: '3882', callerNumber: '01012345678', answeredAt: 1000, endedAt: 2000 };

const recordings = {
  getFolder: vi.fn<Recordings['getFolder']>(),
  setFolder: vi.fn<Recordings['setFolder']>(),
  ensureFolder: vi.fn<Recordings['ensureFolder']>(),
  find: vi.fn<Recordings['find']>(),
  locate: vi.fn<Recordings['locate']>(),
  read: vi.fn<Recordings['read']>(),
} satisfies RecordingsForScreen;
const chooseFolder = vi.fn<(current: string) => Promise<string | null>>();
const openFolder = vi.fn<(folder: string) => void>();
const showFile = vi.fn<(file: string) => void>();

function send(channel: string, event: unknown, ...args: unknown[]): void {
  const listener = registry.listeners.get(channel);
  if (listener === undefined) {
    throw new Error(`${channel} 을 듣는 곳이 없다`);
  }
  listener(event, ...args);
}

// 답하는 곳이 그 자리에서 값을 주기도 하고 나중에 주기도 한다. 어느 쪽이든 기다릴 수 있게 한다.
async function invoke(channel: string, event: unknown, ...args: unknown[]): Promise<unknown> {
  const handler = registry.handlers.get(channel);
  if (handler === undefined) {
    throw new Error(`${channel} 에 답하는 곳이 없다`);
  }
  return Promise.resolve().then(() => handler(event, ...args));
}

describe('녹취 폴더를 만지는 메시지', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    registry.listeners.clear();
    registry.handlers.clear();
    recordings.getFolder.mockReturnValue(FOLDER);
    recordings.ensureFolder.mockReturnValue(FOLDER);
    recordings.find.mockReturnValue(null);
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
      keyphone: { start: vi.fn(), send: vi.fn(), stop: vi.fn() },
      recordings,
      chooseFolder,
      openFolder,
      showFile,
      log: { write: vi.fn(), ensureFolder: vi.fn() },
    });
  });

  it('지금의 녹취 폴더를 알려 준다', async () => {
    await expect(invoke(IPC_CHANNEL.recordingFolderGet, FROM_MAIN)).resolves.toBe(FOLDER);
  });

  it('폴더를 고르면 적어 두고 새 폴더를 알려 준다. 고르는 창은 쓰던 폴더에서 시작한다', async () => {
    chooseFolder.mockResolvedValue('D:\\녹취');
    recordings.getFolder.mockReturnValueOnce(FOLDER).mockReturnValue('D:\\녹취');

    await expect(invoke(IPC_CHANNEL.recordingFolderChoose, FROM_MAIN)).resolves.toBe('D:\\녹취');

    expect(chooseFolder).toHaveBeenCalledExactlyOnceWith(FOLDER);
    expect(recordings.setFolder).toHaveBeenCalledExactlyOnceWith('D:\\녹취');
  });

  it('고르지 않고 닫으면 쓰던 폴더 그대로다', async () => {
    chooseFolder.mockResolvedValue(null);

    await expect(invoke(IPC_CHANNEL.recordingFolderChoose, FROM_MAIN)).resolves.toBe(FOLDER);

    expect(recordings.setFolder).not.toHaveBeenCalled();
  });

  it('폴더 열기: 폴더가 없으면 만들어서 연다. 이 PC 에 있는 파일의 이름을 주면 그 파일의 자리를 보인다', () => {
    send(IPC_CHANNEL.recordingFolderOpen, FROM_MAIN, undefined);
    expect(openFolder).toHaveBeenCalledExactlyOnceWith(FOLDER);
    expect(recordings.ensureFolder).toHaveBeenCalledOnce();

    recordings.find.mockReturnValue(PATH);
    send(IPC_CHANNEL.recordingFolderOpen, FROM_MAIN, FILE);

    expect(showFile).toHaveBeenCalledExactlyOnceWith(PATH);
    expect(openFolder).toHaveBeenCalledOnce();
  });

  it('이 PC 에 없는 파일이나 경로가 섞인 이름으로 열라고 하면 폴더만 연다', () => {
    send(IPC_CHANNEL.recordingFolderOpen, FROM_MAIN, FILE);
    send(IPC_CHANNEL.recordingFolderOpen, FROM_MAIN, `..\\${FILE}`);

    expect(showFile).not.toHaveBeenCalled();
    expect(openFolder).toHaveBeenCalledTimes(2);
    expect(recordings.find).toHaveBeenCalledExactlyOnceWith(FILE);
  });

  it('파일이 이 PC 에 있는지, 방금 끝난 통화의 녹음이 어느 파일인지, 파일의 내용을 알려 준다', async () => {
    const bytes = Buffer.from('RIFF');
    recordings.find.mockReturnValue(PATH);
    recordings.locate.mockReturnValue(FILE);
    recordings.read.mockReturnValue(bytes);

    await expect(invoke(IPC_CHANNEL.recordingHas, FROM_MAIN, FILE)).resolves.toBe(true);
    await expect(invoke(IPC_CHANNEL.recordingLocate, FROM_MAIN, QUERY)).resolves.toBe(FILE);
    await expect(invoke(IPC_CHANNEL.recordingRead, FROM_MAIN, FILE)).resolves.toBe(bytes);
    expect(recordings.locate).toHaveBeenCalledExactlyOnceWith(QUERY);
  });

  it('모양이 다른 값에는 없다고 답하고 폴더를 뒤지지 않는다', async () => {
    await expect(invoke(IPC_CHANNEL.recordingHas, FROM_MAIN, '../x.wav')).resolves.toBe(false);
    await expect(invoke(IPC_CHANNEL.recordingLocate, FROM_MAIN, { exten: 1 })).resolves.toBeNull();
    await expect(invoke(IPC_CHANNEL.recordingRead, FROM_MAIN, 'C:\\x.wav')).resolves.toBeNull();

    expect(recordings.find).not.toHaveBeenCalled();
    expect(recordings.locate).not.toHaveBeenCalled();
    expect(recordings.read).not.toHaveBeenCalled();
  });

  it.each([
    ['알림창', FROM_POPUP],
    ['앱 화면이 아닌 곳', FROM_OUTSIDE],
  ])('%s에는 답하지 않는다', async (_where, from) => {
    send(IPC_CHANNEL.recordingFolderOpen, from, FILE);

    await expect(invoke(IPC_CHANNEL.recordingFolderGet, from)).rejects.toThrow();
    await expect(invoke(IPC_CHANNEL.recordingRead, from, FILE)).rejects.toThrow();
    expect(openFolder).not.toHaveBeenCalled();
    expect(recordings.read).not.toHaveBeenCalled();
  });
});

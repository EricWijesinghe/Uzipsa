import { beforeEach, describe, expect, it, vi } from 'vitest';

import { IPC_CHANNEL } from '../shared/ipc';

import { registerUpdateIpc } from './update-ipc';

import type { Updater } from './updater';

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

const MAIN_ID = 1;
const FROM_MAIN = { senderFrame: { url: 'app://desk/index.html#/' }, sender: { id: MAIN_ID } };
const FROM_POPUP = { senderFrame: { url: 'app://desk/popup.html' }, sender: { id: 2 } };
const FROM_OUTSIDE = { senderFrame: { url: 'https://example.test/' }, sender: { id: MAIN_ID } };
const READY = { phase: 'ready', version: '0.2.0' } as const;

const updater = {
  start: vi.fn<Updater['start']>(),
  getState: vi.fn<Updater['getState']>(),
  install: vi.fn<Updater['install']>(),
} satisfies Updater;

function send(channel: string, event: unknown): void {
  registry.listeners.get(channel)?.(event);
}

function ask(event: unknown): unknown {
  const handler = registry.handlers.get(IPC_CHANNEL.updateGet);
  if (handler === undefined) {
    throw new Error('업데이트 상태에 답하는 곳이 없다');
  }
  return handler(event);
}

describe('업데이트를 다루는 메시지', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    registry.listeners.clear();
    registry.handlers.clear();
    updater.getState.mockReturnValue(READY);
    registerUpdateIpc({
      appUrl: 'app://desk/index.html',
      isMainWindow: ({ id }) => id === MAIN_ID,
      updater,
    });
  });

  it('상담 창이 물으면 지금의 상태를 답하고, "다시 시작"을 시키면 새 버전을 깐다', () => {
    expect(ask(FROM_MAIN)).toBe(READY);

    send(IPC_CHANNEL.updateInstall, FROM_MAIN);

    expect(updater.install).toHaveBeenCalledOnce();
  });

  it('알림창이나 앱 화면이 아닌 곳에는 답하지 않고, 시키는 것도 듣지 않는다', () => {
    for (const from of [FROM_POPUP, FROM_OUTSIDE]) {
      expect(() => ask(from)).toThrow('상담 창이 아닌 곳');
      send(IPC_CHANNEL.updateInstall, from);
    }

    expect(updater.install).not.toHaveBeenCalled();
  });
});

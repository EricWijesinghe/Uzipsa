import { beforeEach, describe, expect, it, vi } from 'vitest';

import { IPC_CHANNEL } from '../shared/ipc';

import { registerRecordingFetchIpc } from './recording-fetch-ipc';

import type { RecordingFetch } from './recording-fetch-types';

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
// 인증 창이 연 남의 페이지.
const FROM_CENTREX = {
  senderFrame: { url: 'https://centrex.uplus.co.kr/premium/' },
  sender: { id: MAIN_ID },
};
const NEEDS_CAPTCHA = { phase: 'needsCaptcha' } as const;

const fetch = {
  getState: vi.fn<RecordingFetch['getState']>(),
  resume: vi.fn<RecordingFetch['resume']>(),
};

function ask(event: unknown): unknown {
  const handler = registry.handlers.get(IPC_CHANNEL.recordingFetchGet);
  if (handler === undefined) {
    throw new Error('녹음 파일 받기의 상태에 답하는 곳이 없다');
  }
  return handler(event);
}

describe('녹음 파일 받기를 다루는 메시지', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    registry.listeners.clear();
    registry.handlers.clear();
    fetch.getState.mockReturnValue(NEEDS_CAPTCHA);
    registerRecordingFetchIpc({
      appUrl: 'app://desk/index.html',
      isMainWindow: ({ id }) => id === MAIN_ID,
      fetch,
    });
  });

  it('상담 창이 물으면 지금의 상태를 답하고, 누르면 인증 창을 보이거나 다시 해 본다', () => {
    expect(ask(FROM_MAIN)).toBe(NEEDS_CAPTCHA);

    registry.listeners.get(IPC_CHANNEL.recordingFetchResume)?.(FROM_MAIN);

    expect(fetch.resume).toHaveBeenCalledOnce();
  });

  it('알림창이나 센트릭스 페이지에는 답하지 않고, 시키는 것도 듣지 않는다', () => {
    for (const from of [FROM_POPUP, FROM_CENTREX]) {
      expect(() => ask(from)).toThrow('상담 창이 아닌 곳');
      registry.listeners.get(IPC_CHANNEL.recordingFetchResume)?.(from);
    }

    expect(fetch.resume).not.toHaveBeenCalled();
  });
});

import { getLang, setLang } from '@desk/ui/i18n';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { IPC_CHANNEL } from '../shared/ipc';

import { registerIpcHandlers } from './ipc-handlers';

import type { PopupFeed } from '../shared/popup';
import type { ConnectionLog } from './connection-log';
import type { MainWindow } from './main-window';
import type { PopupWindow } from './popup-window';
import type { SecretStore } from './secret-store';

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
// 메시지를 보낸 화면: 상담 창, 알림창, 그리고 앱 화면이 아닌 곳.
const FROM_MAIN = { senderFrame: { url: 'app://desk/index.html#/' }, sender: { id: MAIN_ID } };
const FROM_POPUP = { senderFrame: { url: 'app://desk/popup.html' }, sender: { id: POPUP_ID } };
const FROM_OUTSIDE = { senderFrame: { url: 'https://example.test/' }, sender: { id: POPUP_ID } };

const FEED: PopupFeed = { cards: [], clockOffsetMs: 300 };

const window = {
  owns: ({ id }) => id === MAIN_ID,
  show: vi.fn<MainWindow['show']>(),
  isHidden: () => false,
  onVisibilityChange: vi.fn<MainWindow['onVisibilityChange']>(),
  send: vi.fn<MainWindow['send']>(),
  onRendererGone: vi.fn<MainWindow['onRendererGone']>(),
  setTheme: vi.fn<MainWindow['setTheme']>(),
  setMode: vi.fn<MainWindow['setMode']>(),
  load: vi.fn<MainWindow['load']>(),
} satisfies MainWindow;

const popup = {
  owns: ({ id }) => id === POPUP_ID,
  getState: vi.fn<PopupWindow['getState']>(),
  setFeed: vi.fn<PopupWindow['setFeed']>(),
  setConnectionStatus: vi.fn<PopupWindow['setConnectionStatus']>(),
  refresh: vi.fn<PopupWindow['refresh']>(),
  dismissConnection: vi.fn<PopupWindow['dismissConnection']>(),
  resize: vi.fn<PopupWindow['resize']>(),
  setHover: vi.fn<PopupWindow['setHover']>(),
  load: vi.fn<PopupWindow['load']>(),
} satisfies PopupWindow;

const tray = { setStatus: vi.fn<(status: string) => void>() };

const refreshToken = {
  load: vi.fn<SecretStore['load']>(),
  save: vi.fn<SecretStore['save']>(),
  clear: vi.fn<SecretStore['clear']>(),
} satisfies SecretStore;

const log = {
  write: vi.fn<ConnectionLog['write']>(),
  ensureFolder: vi.fn<ConnectionLog['ensureFolder']>(),
} satisfies ConnectionLog;

function send(channel: string, event: unknown, ...args: unknown[]): void {
  const listener = registry.listeners.get(channel);
  if (listener === undefined) {
    throw new Error(`${channel} 을 듣는 곳이 없다`);
  }
  listener(event, ...args);
}

function invoke(channel: string, event: unknown, ...args: unknown[]): unknown {
  const handler = registry.handlers.get(channel);
  if (handler === undefined) {
    throw new Error(`${channel} 에 답하는 곳이 없다`);
  }
  return handler(event, ...args);
}

describe('알림창과 주고받는 메시지', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    registry.listeners.clear();
    registry.handlers.clear();
    registerIpcHandlers({
      appUrl: APP_URL,
      appVersion: '1.2.3',
      window,
      popup,
      tray,
      refreshToken,
      autoStart: { isPackaged: true, getOpenAtLogin: () => true, setOpenAtLogin: vi.fn() },
      keyphone: { start: vi.fn(), send: vi.fn(), stop: vi.fn() },
      recordings: {
        getFolder: vi.fn(),
        setFolder: vi.fn(),
        ensureFolder: vi.fn(),
        find: vi.fn(),
        locate: vi.fn(),
        read: vi.fn(),
      },
      chooseFolder: vi.fn(),
      openFolder: vi.fn(),
      showFile: vi.fn(),
      log,
    });
  });

  describe('화면 언어', () => {
    afterEach(() => {
      setLang('ko');
    });

    it('앱 화면이 고른 언어를 main 의 글(알림 영역 메뉴)에도 쓴다', () => {
      send(IPC_CHANNEL.language, FROM_MAIN, 'en');

      expect(getLang()).toBe('en');
    });

    it('앱 화면이 아닌 곳에서 온 것과 모르는 언어는 받지 않는다', () => {
      send(IPC_CHANNEL.language, FROM_OUTSIDE, 'en');
      send(IPC_CHANNEL.language, FROM_MAIN, 'fr');

      expect(getLang()).toBe('ko');
    });
  });

  describe('보일 카드', () => {
    it('상담 창이 넘긴 카드를 알림창에 넘긴다', () => {
      send(IPC_CHANNEL.popupFeed, FROM_MAIN, FEED);

      expect(popup.setFeed).toHaveBeenCalledExactlyOnceWith(FEED);
    });

    it('상담 창이 아닌 곳에서 온 것과 모양이 다른 것은 받지 않는다', () => {
      send(IPC_CHANNEL.popupFeed, FROM_POPUP, FEED);
      send(IPC_CHANNEL.popupFeed, FROM_OUTSIDE, FEED);
      send(IPC_CHANNEL.popupFeed, FROM_MAIN, { cards: 'x', clockOffsetMs: 0 });
      send(IPC_CHANNEL.popupFeed, FROM_MAIN, null);

      expect(popup.setFeed).not.toHaveBeenCalled();
    });

    it('알림창 화면이 물으면 지금 보일 것을 답한다. 다른 화면에는 답하지 않는다', () => {
      const state = { ...FEED, offline: false };
      popup.getState.mockReturnValue(state);

      expect(invoke(IPC_CHANNEL.popupGetState, FROM_POPUP)).toBe(state);
      expect(() => invoke(IPC_CHANNEL.popupGetState, FROM_MAIN)).toThrow('알림창이 아닌 곳');
    });

    it('연결 상태는 알림 영역 아이콘과 알림창에 같이 알린다', () => {
      send(IPC_CHANNEL.connectionStatus, FROM_MAIN, 'offline');
      send(IPC_CHANNEL.connectionStatus, FROM_MAIN, 'broken');

      expect(tray.setStatus).toHaveBeenCalledExactlyOnceWith('offline');
      expect(popup.setConnectionStatus).toHaveBeenCalledExactlyOnceWith('offline');
    });
  });

  describe('알림창에서 한 일', () => {
    it('카드를 누르면 상담 창을 앞으로 가져오고 어느 통화인지 알린다', () => {
      send(IPC_CHANNEL.popupOpen, FROM_POPUP, 101);

      expect(window.show).toHaveBeenCalledOnce();
      expect(window.send).toHaveBeenCalledExactlyOnceWith(IPC_CHANNEL.popupAction, {
        type: 'open',
        callId: 101,
      });
    });

    it('"전화 N통 더"는 통화 없이 상담 창만 앞으로 가져온다', () => {
      send(IPC_CHANNEL.popupOpen, FROM_POPUP, null);

      expect(window.show).toHaveBeenCalledOnce();
      expect(window.send).toHaveBeenCalledExactlyOnceWith(IPC_CHANNEL.popupAction, {
        type: 'open',
        callId: null,
      });
    });

    it('통화 카드를 닫으면 상담 창에 알리고, 연결 끊김 한 줄을 닫으면 여기서 끝낸다', () => {
      send(IPC_CHANNEL.popupDismiss, FROM_POPUP, 101);

      expect(window.send).toHaveBeenCalledExactlyOnceWith(IPC_CHANNEL.popupAction, {
        type: 'close',
        callId: 101,
      });
      expect(popup.dismissConnection).not.toHaveBeenCalled();

      send(IPC_CHANNEL.popupDismiss, FROM_POPUP, 'connection');

      expect(popup.dismissConnection).toHaveBeenCalledOnce();
      expect(window.send).toHaveBeenCalledOnce();
      expect(window.show).not.toHaveBeenCalled();
    });

    it('"다시 연결"은 상담 창에 알린다', () => {
      send(IPC_CHANNEL.popupRetry, FROM_POPUP);

      expect(window.send).toHaveBeenCalledExactlyOnceWith(IPC_CHANNEL.popupAction, {
        type: 'retry',
      });
    });

    it('카드 묶음의 높이는 올림해서 창 크기에 쓴다', () => {
      send(IPC_CHANNEL.popupResize, FROM_POPUP, 225.4);
      send(IPC_CHANNEL.popupResize, FROM_POPUP, 0);

      expect(popup.resize.mock.calls).toStrictEqual([[226], [0]]);
    });

    it('마우스가 카드 위에 있는지 알린다', () => {
      send(IPC_CHANNEL.popupHover, FROM_POPUP, true);

      expect(popup.setHover).toHaveBeenCalledExactlyOnceWith(true);
    });

    it('알림창이 아닌 곳에서 온 것은 받지 않는다', () => {
      for (const from of [FROM_MAIN, FROM_OUTSIDE]) {
        send(IPC_CHANNEL.popupOpen, from, 101);
        send(IPC_CHANNEL.popupDismiss, from, 101);
        send(IPC_CHANNEL.popupRetry, from);
        send(IPC_CHANNEL.popupResize, from, 226);
        send(IPC_CHANNEL.popupHover, from, true);
      }

      expect(window.show).not.toHaveBeenCalled();
      expect(window.send).not.toHaveBeenCalled();
      expect(popup.resize).not.toHaveBeenCalled();
      expect(popup.setHover).not.toHaveBeenCalled();
    });

    it('정해 둔 모양이 아닌 값은 받지 않는다', () => {
      for (const callId of ['101', 0, -1, 1.5, undefined]) {
        send(IPC_CHANNEL.popupOpen, FROM_POPUP, callId);
        send(IPC_CHANNEL.popupDismiss, FROM_POPUP, callId);
      }
      for (const height of [-1, 10_001, Number.NaN, '226', null]) {
        send(IPC_CHANNEL.popupResize, FROM_POPUP, height);
      }
      send(IPC_CHANNEL.popupHover, FROM_POPUP, 'true');

      expect(window.show).not.toHaveBeenCalled();
      expect(window.send).not.toHaveBeenCalled();
      expect(popup.resize).not.toHaveBeenCalled();
      expect(popup.setHover).not.toHaveBeenCalled();
    });
  });

  // 파일을 못 쓰는 PC(백신이 붙잡음 · 디스크 가득)에서 로그인이 왜 풀리는지 나중에 따져 볼 수 있어야 한다.
  describe('로그인 정보 보관', () => {
    it('저장하지 못하면 까닭을 연결 기록에 남기고 실패를 그대로 올린다', async () => {
      refreshToken.save.mockRejectedValue(
        Object.assign(new Error('operation not permitted'), { code: 'EPERM' }),
      );

      await expect(
        invoke(IPC_CHANNEL.refreshTokenSave, FROM_MAIN, 'refresh-token-value'),
      ).rejects.toThrow('operation not permitted');

      expect(log.write).toHaveBeenCalledExactlyOnceWith(
        'server',
        '이 PC 에 로그인 정보 저장 실패 EPERM',
      );
    });

    it('지우지 못해도 같다', async () => {
      refreshToken.clear.mockImplementation(() => {
        throw Object.assign(new Error('resource busy'), { code: 'EBUSY' });
      });

      await expect(invoke(IPC_CHANNEL.refreshTokenClear, FROM_MAIN)).rejects.toThrow(
        'resource busy',
      );

      expect(log.write).toHaveBeenCalledExactlyOnceWith(
        'server',
        '이 PC 에 로그인 정보 삭제 실패 EBUSY',
      );
    });

    it('잘 되면 아무것도 남기지 않는다. 토큰은 기록에 적지 않는다', async () => {
      refreshToken.save.mockResolvedValue();

      await invoke(IPC_CHANNEL.refreshTokenSave, FROM_MAIN, 'refresh-token-value');
      await invoke(IPC_CHANNEL.refreshTokenClear, FROM_MAIN);

      expect(refreshToken.save).toHaveBeenCalledExactlyOnceWith('refresh-token-value');
      expect(refreshToken.clear).toHaveBeenCalledTimes(1);
      expect(log.write).not.toHaveBeenCalled();
    });
  });
});

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { IPC_CHANNEL, POPUP_WINDOW_ARGUMENT } from '../shared/ipc';

import type { DesktopBridge } from '../shared/bridge';
import type { PopupBridge } from '../shared/popup';

type Listener = (event: unknown, value: unknown) => void;

const electron = vi.hoisted(() => ({
  exposed: new Map<string, unknown>(),
  sent: [] as { channel: string; args: unknown[] }[],
  listeners: new Map<string, Set<(event: unknown, value: unknown) => void>>(),
  answers: new Map<string, unknown>(),
}));

vi.mock('electron', () => ({
  contextBridge: {
    exposeInMainWorld: (name: string, value: unknown): void => {
      electron.exposed.set(name, value);
    },
  },
  ipcRenderer: {
    send: (channel: string, ...args: unknown[]): void => {
      electron.sent.push({ channel, args });
    },
    invoke: async (channel: string): Promise<unknown> =>
      Promise.resolve(electron.answers.get(channel)),
    on: (channel: string, listener: Listener): void => {
      electron.listeners.set(channel, (electron.listeners.get(channel) ?? new Set()).add(listener));
    },
    off: (channel: string, listener: Listener): void => {
      electron.listeners.get(channel)?.delete(listener);
    },
  },
}));

// main 이 화면에 보낸 것처럼 한다.
function push(channel: string, value: unknown): void {
  for (const listener of electron.listeners.get(channel) ?? []) {
    listener({}, value);
  }
}

const STATE = { cards: [], clockOffsetMs: 0, offline: true };

describe('preload', () => {
  const argv = process.argv;

  // preload 는 불러오는 순간에 창을 알아보고 다리를 놓는다. 테스트마다 새로 불러온다.
  async function load(popupWindow: boolean): Promise<void> {
    process.argv = popupWindow ? [...argv, POPUP_WINDOW_ARGUMENT] : argv;
    vi.resetModules();
    await import('./index');
  }

  beforeEach(() => {
    electron.exposed.clear();
    electron.sent.length = 0;
    electron.listeners.clear();
    electron.answers.clear();
  });

  afterEach(() => {
    process.argv = argv;
  });

  describe('상담 창', () => {
    async function desktop(): Promise<DesktopBridge> {
      await load(false);
      return electron.exposed.get('desktop') as DesktopBridge;
    }

    it('window.desktop 만 열린다. 알림창의 것은 없다', async () => {
      await load(false);

      expect([...electron.exposed.keys()]).toStrictEqual(['desktop']);
    });

    it('알림창에 보일 카드를 main 에 넘긴다', async () => {
      const bridge = await desktop();
      const feed = { cards: [], clockOffsetMs: 300 };

      bridge.showPopups(feed);

      expect(electron.sent).toStrictEqual([{ channel: IPC_CHANNEL.popupFeed, args: [feed] }]);
    });

    it('알림창에서 한 일을 듣는다. 모양이 다른 것은 넘기지 않고, 그만 들을 수 있다', async () => {
      const bridge = await desktop();
      const listener = vi.fn<(action: unknown) => void>();
      const stop = bridge.onPopupAction(listener);

      push(IPC_CHANNEL.popupAction, { type: 'open', callId: 101 });
      push(IPC_CHANNEL.popupAction, { type: 'open', callId: 'x' });
      stop();
      push(IPC_CHANNEL.popupAction, { type: 'retry' });

      expect(listener.mock.calls).toStrictEqual([[{ type: 'open', callId: 101 }]]);
    });
  });

  describe('울림 알림창', () => {
    async function popup(): Promise<PopupBridge> {
      await load(true);
      return electron.exposed.get('popup') as PopupBridge;
    }

    it('window.popup 만 열린다. 토큰을 만지는 상담 창의 것은 없다', async () => {
      await load(true);

      expect([...electron.exposed.keys()]).toStrictEqual(['popup']);
    });

    it('지금 보일 것을 물어 받는다. 모양이 다르면 받지 않는다', async () => {
      const bridge = await popup();
      electron.answers.set(IPC_CHANNEL.popupGetState, STATE);

      await expect(bridge.getState()).resolves.toStrictEqual(STATE);

      electron.answers.set(IPC_CHANNEL.popupGetState, { cards: [] });

      await expect(bridge.getState()).rejects.toThrow('모양이 다르다');
    });

    it('바뀐 것을 듣는다. 모양이 다른 것은 넘기지 않고, 그만 들을 수 있다', async () => {
      const bridge = await popup();
      const listener = vi.fn<(state: unknown) => void>();
      const stop = bridge.onState(listener);

      push(IPC_CHANNEL.popupState, STATE);
      push(IPC_CHANNEL.popupState, { cards: 'x' });
      stop();
      push(IPC_CHANNEL.popupState, STATE);

      expect(listener.mock.calls).toStrictEqual([[STATE]]);
    });

    it('한 일을 main 에 알린다: 열기 · 닫기 · 다시 연결 · 높이 · 마우스가 카드 위에 있는지', async () => {
      const bridge = await popup();

      bridge.open(101);
      bridge.open(null);
      bridge.dismiss(101);
      bridge.dismiss('connection');
      bridge.retry();
      bridge.resize(226);
      bridge.setHover(true);

      expect(electron.sent).toStrictEqual([
        { channel: IPC_CHANNEL.popupOpen, args: [101] },
        { channel: IPC_CHANNEL.popupOpen, args: [null] },
        { channel: IPC_CHANNEL.popupDismiss, args: [101] },
        { channel: IPC_CHANNEL.popupDismiss, args: ['connection'] },
        { channel: IPC_CHANNEL.popupRetry, args: [] },
        { channel: IPC_CHANNEL.popupResize, args: [226] },
        { channel: IPC_CHANNEL.popupHover, args: [true] },
      ]);
    });
  });
});

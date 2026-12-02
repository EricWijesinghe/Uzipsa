import { BrowserWindow, screen } from 'electron';

import { IPC_CHANNEL, POPUP_WINDOW_ARGUMENT } from '../shared/ipc';
import { EMPTY_POPUP_FEED } from '../shared/popup';

import { isAppNavigation } from './navigation';

import type { ConnectionStatus } from '../shared/bridge';
import type { PopupFeed, PopupState } from '../shared/popup';

export interface Area {
  readonly x: number;
  readonly y: number;
  readonly width: number;
  readonly height: number;
}

// 카드 묶음의 너비.
export const POPUP_WIDTH = 376;
// 화면 가장자리에서 띄우는 간격.
export const POPUP_EDGE_GAP = 12;
// 카드 그림자가 잘리지 않게 왼쪽 · 위쪽에 두는 빈 자리. 창이 투명해서 보이지 않는다.
export const POPUP_SHADOW_ROOM = 48;

// 창의 자리. 작업 영역(작업 표시줄을 뺀 화면)의 오른쪽 아래에 붙이고, 카드가 늘면 위로 자란다.
// 화면보다 커질 수는 없다 — 넘치는 만큼은 위쪽(오래된 카드)이 잘린다.
export function popupBounds(workArea: Area, stackHeight: number): Area {
  const width = Math.min(POPUP_SHADOW_ROOM + POPUP_WIDTH + POPUP_EDGE_GAP, workArea.width);
  const height = Math.min(POPUP_SHADOW_ROOM + stackHeight + POPUP_EDGE_GAP, workArea.height);
  return {
    x: workArea.x + workArea.width - width,
    y: workArea.y + workArea.height - height,
    width,
    height,
  };
}

export interface PopupWindowOptions {
  readonly appUrl: string;
  // 알림창 화면의 주소.
  readonly url: string;
  readonly preloadFile: string;
  // 상담 창이 보이지 않는가(알림 영역에 숨었거나 최소화).
  readonly isMainHidden: () => boolean;
}

export interface PopupWindow {
  // 메시지를 보낸 화면이 이 알림창인가.
  readonly owns: (sender: { readonly id: number }) => boolean;
  readonly getState: () => PopupState;
  // 상담 창이 보일 카드를 넘겼다.
  readonly setFeed: (feed: PopupFeed) => void;
  readonly setConnectionStatus: (status: ConnectionStatus) => void;
  // 상담 창이 숨거나 다시 보였다. 연결 끊김 한 줄을 띄울지 다시 본다.
  readonly refresh: () => void;
  readonly dismissConnection: () => void;
  // 알림창 화면이 그려 본 카드 묶음의 높이. 0 이면 보일 것이 없다.
  readonly resize: (stackHeight: number) => void;
  readonly setHover: (inside: boolean) => void;
  readonly load: () => Promise<void>;
}

// 다른 프로그램을 보고 있어도 화면 오른쪽 아래에 뜨는 작은 창. 항상 위에 있고 작업 표시줄에 보이지 않는다.
// 초점을 받지 않는다 — 전화가 와도 치던 글이 끊기지 않는다.
export function createPopupWindow(options: PopupWindowOptions): PopupWindow {
  const window = new BrowserWindow({
    ...popupBounds(screen.getPrimaryDisplay().workArea, 0),
    show: false,
    frame: false,
    transparent: true,
    hasShadow: false,
    resizable: false,
    minimizable: false,
    maximizable: false,
    fullscreenable: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    focusable: false,
    webPreferences: {
      preload: options.preloadFile,
      // preload 가 이 창을 알림창으로 알아보는 표시.
      additionalArguments: [POPUP_WINDOW_ARGUMENT],
      sandbox: true,
      contextIsolation: true,
      nodeIntegration: false,
      // 보이지 않는 동안에도 카드가 오면 바로 그려서 높이를 알려야 창을 띄울 수 있다.
      backgroundThrottling: false,
    },
  });

  let feed = EMPTY_POPUP_FEED;
  let status: ConnectionStatus = 'idle';
  // 연결 끊김 한 줄을 상담사가 닫았다. 다시 붙었다가 또 끊기면 다시 보인다.
  let connectionDismissed = false;
  let offline = false;
  let stackHeight = 0;

  function getState(): PopupState {
    return { ...feed, offline };
  }

  function push(): void {
    offline = status === 'offline' && options.isMainHidden() && !connectionDismissed;
    window.webContents.send(IPC_CHANNEL.popupState, getState());
  }

  function place(): void {
    if (stackHeight <= 0) {
      window.hide();
      return;
    }
    window.setBounds(popupBounds(screen.getPrimaryDisplay().workArea, stackHeight));
    if (!window.isVisible()) {
      // 초점을 뺏지 않고 보인다.
      window.showInactive();
    }
  }

  // 빈 자리를 누른 것은 아래 창으로 지나가게 둔다. 마우스가 움직이는 것은 계속 알려 달라고 한다 —
  // 그래야 카드 위로 올라왔을 때 다시 누를 수 있게 바꿀 수 있다.
  window.setIgnoreMouseEvents(true, { forward: true });

  // 해상도나 작업 표시줄이 바뀌면 오른쪽 아래가 다른 곳이 된다. 다시 맞춘다.
  screen.on('display-metrics-changed', place);
  screen.on('display-removed', place);

  // 알림창 화면이 죽으면 다시 띄운다. 그대로 두면 전화가 와도 아무것도 뜨지 않는데 알 길이 없다.
  window.webContents.on('render-process-gone', () => {
    stackHeight = 0;
    window.hide();
    window.webContents.reload();
  });

  window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  window.webContents.on('will-navigate', (event, url) => {
    if (!isAppNavigation(url, options.appUrl)) {
      event.preventDefault();
    }
  });

  return {
    owns: (sender) => sender.id === window.webContents.id,
    getState,
    setFeed: (next) => {
      feed = next;
      push();
    },
    setConnectionStatus: (next) => {
      if (next !== 'offline') {
        connectionDismissed = false;
      }
      status = next;
      push();
    },
    refresh: push,
    dismissConnection: () => {
      connectionDismissed = true;
      push();
    },
    resize: (height) => {
      stackHeight = height;
      place();
    },
    setHover: (inside) => {
      window.setIgnoreMouseEvents(!inside, { forward: true });
    },
    load: async () => window.loadURL(options.url),
  };
}

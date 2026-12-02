import { BrowserWindow, screen } from 'electron';

import { readJsonFile, writeJsonFile } from './json-file';
import { isAppNavigation } from './navigation';
import { TITLE_BAR_COLORS, TITLE_BAR_HEIGHT } from './title-bar';
import { MIN_HEIGHT, MIN_WIDTH, restoreWindowState } from './window-state';

import type { WindowMode, WindowTheme } from '../shared/bridge';
import type { WindowState } from './window-state';

export interface MainWindowOptions {
  readonly appUrl: string;
  readonly preloadFile: string;
  readonly iconFile: string;
  // 상담 창의 위치 · 크기를 적어 두는 파일.
  readonly stateFile: string;
  // 프로그램을 끄는 중인가. 아니면 닫기는 창을 숨기기만 한다.
  readonly isQuitting: () => boolean;
}

export interface MainWindow {
  // 메시지를 보낸 화면이 이 창인가.
  readonly owns: (sender: { readonly id: number }) => boolean;
  readonly show: () => void;
  // 창이 보이지 않는가(알림 영역에 숨었거나 최소화).
  readonly isHidden: () => boolean;
  readonly onVisibilityChange: (listener: () => void) => void;
  // 화면에 알린다.
  readonly send: (channel: string, value: unknown) => void;
  // 화면이 죽어 다시 띄울 때 알린다. reason 은 죽은 까닭이다(crashed · oom · killed 등).
  readonly onRendererGone: (listener: (reason: string) => void) => void;
  readonly setTheme: (theme: WindowTheme) => void;
  // 로그인 창과 상담 창을 오간다. 처음 불렸을 때 창이 보인다.
  readonly setMode: (mode: WindowMode) => void;
  readonly load: () => Promise<void>;
}

const SAVE_DELAY_MS = 500;
// 로그인 창. 크기를 바꿀 수 없다.
const LOGIN_WIDTH = 400;
const LOGIN_HEIGHT = 600;
// 화면이 어느 모양으로 뜰지 알려 주지 못하면(화면이 죽었거나 멈췄으면) 이만큼 기다렸다가 그냥 보인다.
const MODE_WAIT_MS = 3000;

export function createMainWindow(options: MainWindowOptions): MainWindow {
  function savedState(): WindowState {
    return restoreWindowState(
      readJsonFile(options.stateFile),
      screen.getAllDisplays().map((display) => display.workArea),
      screen.getPrimaryDisplay().workArea,
    );
  }

  const initial = savedState();
  const window = new BrowserWindow({
    ...(initial.x !== undefined && initial.y !== undefined ? { x: initial.x, y: initial.y } : {}),
    width: initial.width,
    height: initial.height,
    minWidth: MIN_WIDTH,
    minHeight: MIN_HEIGHT,
    show: false,
    icon: options.iconFile,
    backgroundColor: TITLE_BAR_COLORS.light.color,
    // 제목 표시줄은 화면이 그린다. 최소화 · 최대화 · 닫기 단추만 Windows 가 그 위에 그려서,
    // 단추에 마우스를 올리면 뜨는 창 배치(스냅)까지 그대로 쓴다.
    titleBarStyle: 'hidden',
    titleBarOverlay: { ...TITLE_BAR_COLORS.light, height: TITLE_BAR_HEIGHT },
    // macOS(개발용)에서는 신호등 단추가 왼쪽 위에 온다. 제목 표시줄 높이의 가운데에 맞춘다.
    trafficLightPosition: { x: 14, y: 13 },
    webPreferences: {
      preload: options.preloadFile,
      sandbox: true,
      contextIsolation: true,
      nodeIntegration: false,
      // 창을 닫아 알림 영역에 숨어 있는 동안에도 서버와의 연결을 지킨다.
      // 숨은 창의 타이머를 늦추게 두면 하트비트를 제때 못 보내 서버가 연결을 끊는다.
      backgroundThrottling: false,
    },
  });

  // null 은 화면이 아직 어느 모양으로 뜰지 알려 주지 않은 것이다.
  let mode: WindowMode | null = null;
  let painted = false;
  let saveTimer: NodeJS.Timeout | undefined;
  let modeTimer: NodeJS.Timeout | undefined;
  const goneListeners = new Set<(reason: string) => void>();

  function show(): void {
    if (window.isMinimized()) {
      window.restore();
    }
    window.show();
    window.focus();
  }

  function save(): void {
    // 로그인 창의 크기가 상담 창의 자리로 적히면 안 된다.
    if (mode !== 'main') {
      return;
    }
    // 최대화한 채로 꺼도, 다음에 최대화를 풀면 그 전의 크기로 돌아가도록 최대화 전 크기를 적는다.
    writeJsonFile(options.stateFile, {
      ...window.getNormalBounds(),
      maximized: window.isMaximized(),
    });
  }

  function saveSoon(): void {
    clearTimeout(saveTimer);
    saveTimer = setTimeout(save, SAVE_DELAY_MS);
  }

  function becomeLogin(): void {
    if (window.isMaximized()) {
      window.unmaximize();
    }
    window.setMinimumSize(LOGIN_WIDTH, LOGIN_HEIGHT);
    window.setSize(LOGIN_WIDTH, LOGIN_HEIGHT);
    window.setResizable(false);
    window.setMaximizable(false);
    window.center();
  }

  function becomeMain(): void {
    const state = savedState();
    window.setResizable(true);
    window.setMaximizable(true);
    window.setMinimumSize(MIN_WIDTH, MIN_HEIGHT);
    window.setSize(state.width, state.height);
    if (state.x !== undefined && state.y !== undefined) {
      window.setPosition(state.x, state.y);
    } else {
      window.center();
    }
    if (state.maximized) {
      window.maximize();
    }
  }

  function setMode(next: WindowMode): void {
    if (mode === next) {
      return;
    }
    clearTimeout(modeTimer);
    clearTimeout(saveTimer);
    save();
    // 창 모양을 바꾸는 동안의 이동 · 크기 변화는 사용자가 한 것이 아니다. 적히지 않게 모드를 먼저 비운다.
    mode = null;
    if (next === 'login') {
      becomeLogin();
    } else {
      becomeMain();
    }
    clearTimeout(saveTimer);
    mode = next;
    if (painted && !window.isVisible()) {
      window.show();
    }
  }

  window.on('resize', saveSoon);
  window.on('move', saveSoon);

  window.on('close', (event) => {
    clearTimeout(saveTimer);
    save();
    // 닫기는 끄기가 아니다. 창만 숨기고 알림 영역에 남아 울림을 계속 받는다.
    if (!options.isQuitting()) {
      event.preventDefault();
      window.hide();
    }
  });

  // 첫 화면이 그려지고, 화면이 어느 모양으로 뜰지 정한 뒤에 보인다 — 빈 창이나 크기가 바뀌는 모습이 보이지 않게.
  window.once('ready-to-show', () => {
    painted = true;
    if (mode !== null) {
      window.show();
      return;
    }
    modeTimer = setTimeout(() => {
      setMode('main');
    }, MODE_WAIT_MS);
  });

  // 화면이 죽으면 다시 띄운다. 서버와의 연결 · 키폰 알림 · 알림창에 보낼 카드가 모두 이 화면에서 돈다 —
  // 그대로 두면 알림 영역의 아이콘은 켜져 있는데 전화가 와도 아무것도 뜨지 않고, 창을 열면 빈 화면이다.
  // 다시 뜬 화면은 켤 때처럼 보관해 둔 로그인 정보로 스스로 로그인한다.
  window.webContents.on('render-process-gone', (_event, details) => {
    for (const listener of goneListeners) {
      listener(details.reason);
    }
    window.webContents.reload();
  });

  // 화면이 새 창을 열거나 바깥 주소로 옮겨 가지 못하게 한다 — 끼어든 주소가 앱 창 안에서 열리지 않게.
  window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  window.webContents.on('will-navigate', (event, url) => {
    if (!isAppNavigation(url, options.appUrl)) {
      event.preventDefault();
    }
  });

  return {
    owns: (sender) => sender.id === window.webContents.id,
    show,
    isHidden: () => !window.isVisible() || window.isMinimized(),
    onVisibilityChange: (listener) => {
      window.on('show', listener);
      window.on('hide', listener);
      window.on('minimize', listener);
      window.on('restore', listener);
    },
    send: (channel, value) => {
      window.webContents.send(channel, value);
    },
    onRendererGone: (listener) => {
      goneListeners.add(listener);
    },
    setMode,
    setTheme: (theme) => {
      const colors = TITLE_BAR_COLORS[theme];
      window.setBackgroundColor(colors.color);
      // 창 단추를 Windows 가 그릴 때만 색을 바꿀 수 있다. macOS 의 신호등 단추는 색이 정해져 있다.
      if (process.platform !== 'darwin') {
        window.setTitleBarOverlay({ ...colors, height: TITLE_BAR_HEIGHT });
      }
    },
    load: async () => window.loadURL(options.appUrl),
  };
}

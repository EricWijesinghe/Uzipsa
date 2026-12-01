import { beforeEach, describe, expect, it, vi } from 'vitest';

import { IPC_CHANNEL, POPUP_WINDOW_ARGUMENT } from '../shared/ipc';

import { fakeScreen, FakeWindow, WORK_AREA } from './fake-window';
import { createPopupWindow, popupBounds } from './popup-window';

import type { PopupCard, PopupFeed } from '../shared/popup';
import type { PopupWindow } from './popup-window';

vi.mock('electron', async () => {
  const { FakeWindow: BrowserWindow, fakeScreen: screen } = await import('./fake-window');
  return { BrowserWindow, screen };
});

function lastWindow(): FakeWindow {
  const window = FakeWindow.last;
  if (window === null) {
    throw new Error('창을 만들지 않았다');
  }
  return window;
}

const CARD: PopupCard = {
  callId: 101,
  status: 'RINGING',
  statusDetail: null,
  ringingSince: 1_794_000_000_000,
  talkingSince: null,
  pickedUp: false,
  seat: '자리 2',
  brandName: '가브랜드',
  regionName: '광주',
  district: '북구',
  inflowSourceName: '네이버',
  virtualNumber: '050712345678',
  callerNumber: '01012345678',
  previousCallCount: 1,
  lastCall: null,
};
const FEED: PopupFeed = { cards: [CARD], clockOffsetMs: 1200 };

describe('알림창의 자리', () => {
  it('작업 영역의 오른쪽 아래에 붙인다. 그림자 자리와 가장자리 간격만큼 카드 묶음보다 크다', () => {
    expect(popupBounds(WORK_AREA, 226)).toStrictEqual({
      x: 1920 - 436,
      y: 1032 - 286,
      width: 48 + 376 + 12,
      height: 48 + 226 + 12,
    });
  });

  it('카드가 늘면 아래는 그대로 두고 위로 자란다', () => {
    const one = popupBounds(WORK_AREA, 226);
    const two = popupBounds(WORK_AREA, 460);

    expect(two.y + two.height).toBe(one.y + one.height);
    expect(two.height - one.height).toBe(234);
  });

  it('작업 표시줄이 왼쪽 · 위에 있어 작업 영역이 0 에서 시작하지 않아도 그 안에 놓는다', () => {
    const bounds = popupBounds({ x: 48, y: 30, width: 1232, height: 690 }, 100);

    expect(bounds.x + bounds.width).toBe(1280);
    expect(bounds.y + bounds.height).toBe(720);
  });

  it('화면보다 커지지 않는다', () => {
    const bounds = popupBounds({ x: 0, y: 0, width: 400, height: 600 }, 2000);

    expect(bounds).toStrictEqual({ x: 0, y: 0, width: 400, height: 600 });
  });
});

describe('알림창', () => {
  let mainHidden = false;

  function create(): PopupWindow {
    return createPopupWindow({
      appUrl: 'app://desk/index.html',
      url: 'app://desk/popup.html',
      preloadFile: '/app/out/preload/index.cjs',
      isMainHidden: () => mainHidden,
    });
  }

  function states(): unknown[] {
    return lastWindow()
      .sent.filter((message) => message.channel === IPC_CHANNEL.popupState)
      .map((message) => message.value);
  }

  beforeEach(() => {
    mainHidden = false;
    FakeWindow.last = null;
    fakeScreen.reset();
  });

  it('항상 위에 있고, 작업 표시줄에 보이지 않고, 초점을 받지 않는 테두리 없는 투명한 창이다', () => {
    create();

    expect(lastWindow().options).toMatchObject({
      show: false,
      frame: false,
      transparent: true,
      skipTaskbar: true,
      alwaysOnTop: true,
      focusable: false,
      resizable: false,
    });
  });

  it('화면은 격리해 띄우고, preload 가 알림창으로 알아보게 표시를 넘긴다', () => {
    create();

    expect(lastWindow().options['webPreferences']).toMatchObject({
      preload: '/app/out/preload/index.cjs',
      additionalArguments: [POPUP_WINDOW_ARGUMENT],
      sandbox: true,
      contextIsolation: true,
      nodeIntegration: false,
      backgroundThrottling: false,
    });
  });

  it('알림창 화면을 불러온다', async () => {
    await create().load();

    expect(lastWindow().calls).toContain('load app://desk/popup.html');
  });

  it('처음에는 빈 자리를 누른 것이 아래 창으로 지나가게 하고, 마우스가 카드 위에 오면 누를 수 있게 바꾼다', () => {
    const popup = create();

    expect(lastWindow().calls).toContain('ignore-mouse true forward=true');

    popup.setHover(true);
    popup.setHover(false);

    expect(lastWindow().calls.slice(-2)).toStrictEqual([
      'ignore-mouse false forward=true',
      'ignore-mouse true forward=true',
    ]);
  });

  describe('보이기', () => {
    it('화면이 카드 묶음의 높이를 알려 오면 그만큼 창을 잡고, 초점을 뺏지 않고 보인다', () => {
      const popup = create();

      popup.resize(226);

      expect(lastWindow().calls.slice(-2)).toStrictEqual([
        `bounds ${1920 - 436},${1032 - 286} 436x286`,
        'showInactive',
      ]);
      expect(lastWindow().calls).not.toContain('show');
      expect(lastWindow().calls).not.toContain('focus');
    });

    it('이미 보이고 있으면 크기만 바꾼다', () => {
      const popup = create();
      popup.resize(226);
      lastWindow().calls.length = 0;

      popup.resize(460);

      expect(lastWindow().calls).toStrictEqual([`bounds ${1920 - 436},${1032 - 520} 436x520`]);
    });

    it('높이가 0 이면 보일 것이 없다 — 창을 숨긴다', () => {
      const popup = create();
      popup.resize(226);

      popup.resize(0);

      expect(lastWindow().isVisible()).toBe(false);
    });

    it('해상도나 작업 표시줄이 바뀌면 새 오른쪽 아래에 다시 맞춘다', () => {
      const popup = create();
      popup.resize(226);
      fakeScreen.workArea = { x: 0, y: 0, width: 1280, height: 680 };

      fakeScreen.emit('display-metrics-changed');

      expect(lastWindow().calls.at(-1)).toBe(`bounds ${1280 - 436},${680 - 286} 436x286`);
    });

    it('숨어 있는 동안 해상도가 바뀌어도 창을 띄우지 않는다', () => {
      create();

      fakeScreen.emit('display-metrics-changed');

      expect(lastWindow().isVisible()).toBe(false);
    });
  });

  describe('보일 것', () => {
    it('상담 창이 넘긴 카드를 알림창 화면에 보낸다. 화면이 물어 오면 지금 것을 답한다', () => {
      const popup = create();

      popup.setFeed(FEED);

      expect(states()).toStrictEqual([{ ...FEED, offline: false }]);
      expect(popup.getState()).toStrictEqual({ ...FEED, offline: false });
    });

    it('처음에는 보일 것이 없다', () => {
      expect(create().getState()).toStrictEqual({ cards: [], clockOffsetMs: 0, offline: false });
    });
  });

  describe('연결 끊김 한 줄', () => {
    it('상담 창이 숨어 있는 동안 연결이 끊기면 보인다', () => {
      const popup = create();
      mainHidden = true;

      popup.setConnectionStatus('offline');

      expect(popup.getState().offline).toBe(true);
      expect(states().at(-1)).toMatchObject({ offline: true });
    });

    it('상담 창이 보이는 동안에는 보이지 않는다 — 창 안의 정보 막대가 알린다', () => {
      const popup = create();

      popup.setConnectionStatus('offline');

      expect(popup.getState().offline).toBe(false);
    });

    it('다시 연결하는 중일 때는 아직 보이지 않는다', () => {
      const popup = create();
      mainHidden = true;

      popup.setConnectionStatus('reconnecting');

      expect(popup.getState().offline).toBe(false);
    });

    it('끊긴 채로 상담 창을 숨기면 보이고, 다시 보이면 사라진다', () => {
      const popup = create();
      popup.setConnectionStatus('offline');

      mainHidden = true;
      popup.refresh();

      expect(popup.getState().offline).toBe(true);

      mainHidden = false;
      popup.refresh();

      expect(popup.getState().offline).toBe(false);
    });

    it('다시 붙으면 스스로 사라진다', () => {
      const popup = create();
      mainHidden = true;
      popup.setConnectionStatus('offline');

      popup.setConnectionStatus('online');

      expect(popup.getState().offline).toBe(false);
    });

    it('상담사가 닫으면 사라지고, 다시 붙었다가 또 끊기면 다시 보인다', () => {
      const popup = create();
      mainHidden = true;
      popup.setConnectionStatus('offline');

      popup.dismissConnection();

      expect(popup.getState().offline).toBe(false);

      popup.setConnectionStatus('offline');

      expect(popup.getState().offline).toBe(false);

      popup.setConnectionStatus('reconnecting');
      popup.setConnectionStatus('offline');

      expect(popup.getState().offline).toBe(true);
    });
  });

  it('메시지를 보낸 화면이 이 알림창인지 가려낸다', () => {
    const popup = create();
    const { id } = lastWindow().webContents;

    expect(popup.owns({ id })).toBe(true);
    expect(popup.owns({ id: id + 1 })).toBe(false);
  });

  it('알림창 화면이 죽으면 창을 숨기고 다시 띄운다', () => {
    const popup = create();
    popup.resize(226);

    lastWindow().emit('webContents:render-process-gone');

    expect(lastWindow().isVisible()).toBe(false);
    expect(lastWindow().calls.at(-1)).toBe('reload');
  });

  it('화면이 새 창을 열지 못하게 하고, 앱 밖 주소로 옮겨 가는 것을 막는다', () => {
    create();
    const outside = { preventDefault: vi.fn<() => void>() };
    const inside = { preventDefault: vi.fn<() => void>() };

    lastWindow().emit('webContents:will-navigate', outside, 'https://example.test/');
    lastWindow().emit('webContents:will-navigate', inside, 'app://desk/popup.html');

    expect(lastWindow().openHandler?.()).toStrictEqual({ action: 'deny' });
    expect(outside.preventDefault).toHaveBeenCalledOnce();
    expect(inside.preventDefault).not.toHaveBeenCalled();
  });
});

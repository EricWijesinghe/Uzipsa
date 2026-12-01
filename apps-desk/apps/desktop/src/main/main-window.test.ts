import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { FakeWindow } from './fake-window';
import { createMainWindow } from './main-window';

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

function closeEvent(): { readonly preventDefault: ReturnType<typeof vi.fn<() => void>> } {
  return { preventDefault: vi.fn<() => void>() };
}

describe('상담 창', () => {
  let directory = '';
  let stateFile = '';
  let quitting = false;
  const platform = process.platform;

  function create(): ReturnType<typeof createMainWindow> {
    return createMainWindow({
      appUrl: 'app://desk/index.html',
      preloadFile: '/app/out/preload/index.cjs',
      iconFile: '/app/resources/icon.png',
      stateFile,
      isQuitting: () => quitting,
    });
  }

  // 상담 창 모양으로 떠 있는 상태에서 시작한다. 그때까지 부른 것은 지운다.
  function createShown(): ReturnType<typeof createMainWindow> {
    const window = create();
    lastWindow().emit('ready-to-show');
    window.setMode('main');
    lastWindow().calls.length = 0;
    return window;
  }

  function saved(): unknown {
    return JSON.parse(readFileSync(stateFile, 'utf8'));
  }

  beforeEach(() => {
    directory = mkdtempSync(join(tmpdir(), 'desk-window-'));
    stateFile = join(directory, 'window-state.json');
    quitting = false;
    FakeWindow.last = null;
  });

  afterEach(() => {
    vi.useRealTimers();
    Object.defineProperty(process, 'platform', { value: platform });
    rmSync(directory, { recursive: true, force: true });
  });

  it('제목 표시줄은 화면이 그리고 창 단추만 Windows 가 그리게 한다. 최소 크기는 640 × 480 이다', () => {
    create();

    expect(lastWindow().options).toMatchObject({
      minWidth: 640,
      minHeight: 480,
      show: false,
      titleBarStyle: 'hidden',
      titleBarOverlay: { color: '#ebeef2', symbolColor: '#1a1f27', height: 40 },
      webPreferences: {
        preload: '/app/out/preload/index.cjs',
        sandbox: true,
        contextIsolation: true,
        nodeIntegration: false,
      },
    });
  });

  it('숨어 있는 동안에도 화면의 타이머를 늦추지 않는다 — 알림 영역에 숨은 채로 서버와의 연결을 지킨다', () => {
    create();

    expect(lastWindow().options).toMatchObject({
      webPreferences: { backgroundThrottling: false },
    });
  });

  it('처음에는 기본 크기로, 위치 없이(화면 가운데) 만든다', () => {
    create();

    expect(lastWindow().options).toMatchObject({ width: 1440, height: 900 });
    expect(lastWindow().options).not.toHaveProperty('x');
  });

  it('첫 화면이 그려져도, 화면이 어느 모양으로 뜰지 알려 줄 때까지는 보이지 않는다', () => {
    const window = create();

    lastWindow().emit('ready-to-show');
    expect(lastWindow().calls).not.toContain('show');

    window.setMode('login');
    expect(lastWindow().calls.at(-1)).toBe('show');
  });

  it('모양을 먼저 알려 줬으면 첫 화면이 그려질 때 보인다', () => {
    const window = create();

    window.setMode('login');
    expect(lastWindow().calls).not.toContain('show');

    lastWindow().emit('ready-to-show');
    expect(lastWindow().calls.at(-1)).toBe('show');
  });

  it('화면이 3초 안에 모양을 알려 주지 못하면 상담 창 모양으로 그냥 보인다', () => {
    vi.useFakeTimers();
    create();

    lastWindow().emit('ready-to-show');
    vi.advanceTimersByTime(2999);
    expect(lastWindow().calls).not.toContain('show');

    vi.advanceTimersByTime(1);
    expect(lastWindow().calls.at(-1)).toBe('show');
  });

  it('로그인 창은 400 × 600 이고 크기를 바꿀 수 없으며 화면 가운데에 뜬다', () => {
    const window = create();
    lastWindow().maximized = true;

    window.setMode('login');

    expect(lastWindow().calls).toStrictEqual([
      'unmaximize',
      'min 400x600',
      'size 400x600',
      'resizable false',
      'maximizable false',
      'center',
    ]);
  });

  it('상담 창으로 바뀔 때 저장해 둔 위치 · 크기 · 최대화를 되살린다', () => {
    writeFileSync(
      stateFile,
      JSON.stringify({ x: 100, y: 60, width: 1200, height: 800, maximized: true }),
    );
    const window = create();
    window.setMode('login');
    lastWindow().calls.length = 0;

    window.setMode('main');

    expect(lastWindow().calls).toStrictEqual([
      'resizable true',
      'maximizable true',
      'min 640x480',
      'size 1200x800',
      'position 100,60',
      'maximize',
    ]);
  });

  it('저장해 둔 위치가 없으면 상담 창을 화면 가운데에 둔다', () => {
    const window = create();

    window.setMode('main');

    expect(lastWindow().calls).toStrictEqual([
      'resizable true',
      'maximizable true',
      'min 640x480',
      'size 1440x900',
      'center',
    ]);
  });

  it('같은 모양을 다시 알려 주면 아무것도 하지 않는다', () => {
    const window = createShown();

    window.setMode('main');

    expect(lastWindow().calls).toStrictEqual([]);
  });

  it('닫기는 끄기가 아니다: 창을 숨기기만 하고 위치 · 크기를 적어 둔다', () => {
    createShown();
    const event = closeEvent();

    lastWindow().emit('close', event);

    expect(event.preventDefault).toHaveBeenCalledTimes(1);
    expect(lastWindow().calls).toStrictEqual(['hide']);
    expect(saved()).toStrictEqual({ x: 40, y: 50, width: 1200, height: 800, maximized: false });
  });

  it('프로그램을 끄는 중이면 닫기를 막지 않는다', () => {
    createShown();
    quitting = true;
    const event = closeEvent();

    lastWindow().emit('close', event);

    expect(event.preventDefault).not.toHaveBeenCalled();
    expect(lastWindow().calls).toStrictEqual([]);
  });

  it('창을 옮기거나 크기를 바꾸면 잠시 뒤 한 번만 적어 둔다', () => {
    vi.useFakeTimers();
    createShown();

    lastWindow().emit('resize');
    lastWindow().emit('move');
    lastWindow().bounds = { x: 10, y: 20, width: 900, height: 700 };
    lastWindow().emit('resize');
    expect(() => readFileSync(stateFile, 'utf8')).toThrow(/ENOENT/);

    vi.advanceTimersByTime(500);
    expect(saved()).toMatchObject({ x: 10, width: 900 });
  });

  it('로그인 창의 크기 · 위치는 적지 않는다 — 상담 창의 자리가 로그인 창 크기로 덮이면 안 된다', () => {
    vi.useFakeTimers();
    const window = createShown();
    lastWindow().emit('resize');

    window.setMode('login');
    expect(saved()).toMatchObject({ width: 1200, height: 800 });

    lastWindow().bounds = { x: 700, y: 200, width: 400, height: 600 };
    lastWindow().emit('resize');
    lastWindow().emit('move');
    vi.advanceTimersByTime(500);
    lastWindow().emit('close', closeEvent());

    expect(saved()).toMatchObject({ width: 1200, height: 800 });
  });

  it('다시 보일 때는 최소화를 풀고 앞으로 가져온다', () => {
    const window = createShown();
    lastWindow().minimized = true;

    window.show();

    expect(lastWindow().calls).toStrictEqual(['restore', 'show', 'focus']);
  });

  it('테마를 알리면 Windows 에서는 창 단추의 색도 맞춘다', () => {
    Object.defineProperty(process, 'platform', { value: 'win32' });
    const window = create();

    window.setTheme('light');

    expect(lastWindow().calls).toStrictEqual([
      'background #ebeef2',
      'overlay {"color":"#ebeef2","symbolColor":"#1a1f27","height":40}',
    ]);
  });

  it('macOS 에서는 창 단추의 색을 바꿀 수 없으므로 바탕만 바꾼다', () => {
    Object.defineProperty(process, 'platform', { value: 'darwin' });
    const window = create();

    window.setTheme('light');

    expect(lastWindow().calls).toStrictEqual(['background #ebeef2']);
  });

  it('화면이 새 창을 열지 못하게 하고, 앱 밖 주소로 옮겨 가는 것을 막는다', () => {
    create();
    const outside = closeEvent();
    const inside = closeEvent();

    lastWindow().emit('webContents:will-navigate', outside, 'https://example.test/');
    lastWindow().emit('webContents:will-navigate', inside, 'app://desk/index.html#/history');

    expect(lastWindow().openHandler?.()).toStrictEqual({ action: 'deny' });
    expect(outside.preventDefault).toHaveBeenCalledTimes(1);
    expect(inside.preventDefault).not.toHaveBeenCalled();
  });

  describe('알림창이 알아야 하는 것', () => {
    it('알림 영역에 숨었거나 최소화했으면 보이지 않는 것이다', () => {
      const window = createShown();

      expect(window.isHidden()).toBe(false);

      lastWindow().minimized = true;

      expect(window.isHidden()).toBe(true);

      lastWindow().minimized = false;
      lastWindow().emit('close', closeEvent());

      expect(window.isHidden()).toBe(true);
    });

    it('숨거나 다시 보일 때, 최소화하거나 되돌릴 때 알린다', () => {
      const window = createShown();
      const listener = vi.fn<() => void>();
      window.onVisibilityChange(listener);

      for (const event of ['hide', 'show', 'minimize', 'restore']) {
        lastWindow().emit(event);
      }
      lastWindow().emit('resize');

      expect(listener).toHaveBeenCalledTimes(4);
    });

    it('화면에 알림창에서 한 일을 보낸다', () => {
      const window = createShown();

      window.send('popup:action', { type: 'retry' });

      expect(lastWindow().sent).toStrictEqual([
        { channel: 'popup:action', value: { type: 'retry' } },
      ]);
    });

    it('메시지를 보낸 화면이 이 창인지 가려낸다', () => {
      const window = createShown();
      const { id } = lastWindow().webContents;

      expect(window.owns({ id })).toBe(true);
      expect(window.owns({ id: id + 1 })).toBe(false);
    });
  });

  it('앱 주소를 불러온다', async () => {
    await create().load();

    expect(lastWindow().calls).toStrictEqual(['load app://desk/index.html']);
  });

  // 서버와의 연결 · 키폰 알림 · 알림창에 보낼 카드가 모두 이 화면에서 돈다. 죽은 채로 두면 전화가 와도 아무것도 뜨지 않는다.
  it('화면이 죽으면 까닭을 알리고 다시 띄운다', () => {
    const window = createShown();
    const onGone = vi.fn<(reason: string) => void>();
    window.onRendererGone(onGone);

    lastWindow().emit('webContents:render-process-gone', {}, { reason: 'oom' });

    expect(onGone).toHaveBeenCalledExactlyOnceWith('oom');
    expect(lastWindow().calls).toStrictEqual(['reload']);
  });

  it('창이 알림 영역에 숨어 있을 때 죽어도 다시 띄운다. 창을 꺼내 보이지는 않는다', () => {
    createShown();
    lastWindow().emit('close', closeEvent());
    lastWindow().calls.length = 0;

    lastWindow().emit('webContents:render-process-gone', {}, { reason: 'crashed' });

    expect(lastWindow().calls).toStrictEqual(['reload']);
    expect(lastWindow().isVisible()).toBe(false);
  });
});

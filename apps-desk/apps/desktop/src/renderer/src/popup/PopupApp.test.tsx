import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { LEAVE_MS, PopupApp } from './PopupApp';
import { card, PC_NOW, stateOf } from './test-popup';

import type { PopupBridge, PopupState } from '../../../shared/popup';

interface Fake {
  readonly bridge: {
    readonly [Name in keyof PopupBridge]: ReturnType<typeof vi.fn<PopupBridge[Name]>>;
  };
  // main 이 바뀐 것을 보낸 것처럼 한다.
  readonly push: (state: PopupState) => void;
}

function fakeBridge(first: PopupState): Fake {
  let listener: ((state: PopupState) => void) | null = null;
  const bridge = {
    getState: vi.fn<PopupBridge['getState']>(async () => Promise.resolve(first)),
    onState: vi.fn<PopupBridge['onState']>((next) => {
      listener = next;
      return () => {
        listener = null;
      };
    }),
    open: vi.fn<PopupBridge['open']>(),
    dismiss: vi.fn<PopupBridge['dismiss']>(),
    retry: vi.fn<PopupBridge['retry']>(),
    resize: vi.fn<PopupBridge['resize']>(),
    setHover: vi.fn<PopupBridge['setHover']>(),
  };
  return {
    bridge,
    push: (state) => {
      act(() => {
        listener?.(state);
      });
    },
  };
}

// 알림창을 그리고, 처음 보일 것을 받아 그릴 때까지 기다린다.
async function show(first: PopupState): Promise<Fake> {
  const fake = fakeBridge(first);
  render(<PopupApp bridge={fake.bridge} />);
  await act(async () => {
    await vi.advanceTimersByTimeAsync(0);
  });
  return fake;
}

function popups(): HTMLElement[] {
  return screen.queryAllByRole('alertdialog');
}

function head(popup: HTMLElement | undefined): string {
  return popup?.querySelector('.popup__head')?.textContent ?? '';
}

// jsdom 은 크기를 재지 않는다. 카드 묶음의 높이를 정해 주고, 크기가 바뀌었다고 알리는 흉내를 낸다.
let stackHeight = 0;
const resizeListeners = new Set<() => void>();

class FakeResizeObserver {
  private readonly listener: () => void;

  constructor(listener: () => void) {
    this.listener = listener;
  }

  observe(): void {
    resizeListeners.add(this.listener);
    this.listener();
  }

  disconnect(): void {
    resizeListeners.delete(this.listener);
  }
}

function resizeTo(height: number): void {
  stackHeight = height;
  for (const listener of resizeListeners) {
    listener();
  }
}

describe('울림 알림창', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(PC_NOW);
    stackHeight = 0;
    resizeListeners.clear();
    vi.stubGlobal('ResizeObserver', FakeResizeObserver);
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(
      () => new DOMRect(0, 0, 376, stackHeight),
    );
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  describe('보일 것 받기', () => {
    it('뜨자마자 지금 보일 것을 물어 그린다', async () => {
      await show(stateOf([card(101)]));

      expect(popups()).toHaveLength(1);
    });

    it('그 뒤로 바뀐 것이 오면 바꿔 그린다', async () => {
      const fake = await show(stateOf([card(101)]));

      fake.push(stateOf([card(101), card(102)]));

      expect(popups()).toHaveLength(2);

      fake.push(stateOf([]));

      expect(popups()).toHaveLength(0);
    });

    it('처음 것을 묻는 사이에 바뀐 것이 먼저 오면, 늦게 온 답으로 덮지 않는다', async () => {
      const fake = fakeBridge(stateOf([]));
      render(<PopupApp bridge={fake.bridge} />);

      fake.push(stateOf([card(101)]));
      await act(async () => {
        await vi.advanceTimersByTimeAsync(0);
      });

      expect(popups()).toHaveLength(1);
    });
  });

  describe('상태', () => {
    it('울리는 중에는 몇 초째인지와 내 자리를 보인다. 서버 시각으로 세고, 초가 넘어가면 따라간다', async () => {
      await show(stateOf([card(101)]));

      expect(popups()[0]).toHaveAttribute('data-status', 'RINGING');
      expect(head(popups()[0])).toBe('울리는 중00:06· 자리 2');

      await act(async () => {
        await vi.advanceTimersByTimeAsync(2000);
      });

      expect(head(popups()[0])).toBe('울리는 중00:08· 자리 2');
    });

    it('통화가 끝나도 카드는 사라지지 않고 상태만 바뀐다', async () => {
      const fake = await show(stateOf([card(101)]));

      fake.push(stateOf([card(101, { status: 'MISSED' })]));

      expect(popups()).toHaveLength(1);
      expect(head(popups()[0])).toBe('부재중· 자리 2');
    });
  });

  describe('여러 통화', () => {
    it('위로 쌓는다 — 새 통화가 맨 아래다', async () => {
      await show(stateOf([card(101), card(102, { regionName: '목포' })]));

      expect(popups().map((popup) => popup.getAttribute('aria-label'))).toStrictEqual([
        '가브랜드 광주',
        '가브랜드 목포',
      ]);
    });

    it('셋을 넘으면 새 것 셋만 보이고, 나머지는 맨 위에 "전화 N통 더" 한 줄로 접는다', async () => {
      const fake = await show(
        stateOf([101, 102, 103, 104, 105].map((callId) => card(callId, { district: `${callId}` }))),
      );

      expect(
        popups().map((popup) => popup.querySelector('.popup__district')?.textContent),
      ).toStrictEqual(['103', '104', '105']);
      const more = screen.getByRole('button', { name: '전화 2통 더' });

      expect(more.nextElementSibling).toBe(popups()[0]);

      fireEvent.click(more);

      expect(fake.bridge.open).toHaveBeenCalledExactlyOnceWith(null);
    });

    it('셋까지는 접지 않는다', async () => {
      await show(stateOf([card(101), card(102), card(103)]));

      expect(popups()).toHaveLength(3);
      expect(screen.queryByRole('button', { name: /통 더$/ })).toBeNull();
    });
  });

  describe('누르기 · 닫기', () => {
    it('카드를 누르면 상담 화면에서 그 통화를 열라고 알린다', async () => {
      const fake = await show(stateOf([card(101), card(102)]));

      fireEvent.click(
        within(popups()[1] ?? document.body).getByRole('button', { name: '상담 화면에서 열기' }),
      );

      expect(fake.bridge.open).toHaveBeenCalledExactlyOnceWith(102);
      expect(fake.bridge.dismiss).not.toHaveBeenCalled();
    });

    it('닫기를 누르면 사라지는 움직임을 보인 뒤에 닫았다고 알린다', async () => {
      const fake = await show(stateOf([card(101)]));

      fireEvent.click(screen.getByRole('button', { name: '알림창 닫기' }));

      expect(popups()[0]).toHaveAttribute('data-leaving', 'true');
      expect(fake.bridge.dismiss).not.toHaveBeenCalled();

      act(() => {
        vi.advanceTimersByTime(LEAVE_MS);
      });

      expect(fake.bridge.dismiss).toHaveBeenCalledExactlyOnceWith(101);
    });

    it('닫는 중에 닫기를 또 눌러도 한 번만 알린다', async () => {
      const fake = await show(stateOf([card(101)]));
      const close = screen.getByRole('button', { name: '알림창 닫기' });

      fireEvent.click(close);
      fireEvent.click(close);
      act(() => {
        vi.advanceTimersByTime(LEAVE_MS);
      });

      expect(fake.bridge.dismiss).toHaveBeenCalledOnce();
    });
  });

  describe('서버 연결 끊김', () => {
    it('상담 창이 숨어 있는 동안 끊기면 맨 아래에 한 줄로 알린다', async () => {
      await show(stateOf([card(101)], true));
      const alert = screen.getByRole('alert');

      expect(alert).toHaveTextContent('서버 연결 끊김다시 연결');
      expect(alert.previousElementSibling).toBe(popups()[0]);
    });

    it('통화 카드가 없어도 뜬다', async () => {
      await show(stateOf([], true));

      expect(screen.getByRole('alert')).toBeInTheDocument();
    });

    it('"다시 연결"을 누르면 알린다', async () => {
      const fake = await show(stateOf([], true));

      fireEvent.click(screen.getByRole('button', { name: '다시 연결' }));

      expect(fake.bridge.retry).toHaveBeenCalledOnce();
    });

    it('닫으면 사라지는 움직임 뒤에 닫았다고 알린다', async () => {
      const fake = await show(stateOf([], true));

      fireEvent.click(screen.getByRole('button', { name: '알림창 닫기' }));
      act(() => {
        vi.advanceTimersByTime(LEAVE_MS);
      });

      expect(fake.bridge.dismiss).toHaveBeenCalledExactlyOnceWith('connection');
    });

    it('다시 붙으면 사라진다', async () => {
      const fake = await show(stateOf([], true));

      fake.push(stateOf([]));

      expect(screen.queryByRole('alert')).toBeNull();
    });
  });

  describe('창 크기와 마우스', () => {
    it('카드 묶음의 높이를 알린다. 높이가 바뀌면 다시 알린다', async () => {
      const fake = await show(stateOf([card(101)]));

      resizeTo(226);
      resizeTo(460);

      expect(fake.bridge.resize.mock.calls.slice(-2)).toStrictEqual([[226], [460]]);
    });

    it('보일 것이 없으면 높이 0 을 알린다 — 창이 숨는다', async () => {
      const fake = await show(stateOf([]));

      expect(fake.bridge.resize).toHaveBeenLastCalledWith(0);
    });

    it('마우스가 카드 위에 오면 누를 수 있게, 카드 밖 빈 자리로 가면 아래 창으로 지나가게 알린다', async () => {
      const fake = await show(stateOf([card(101)]));
      const body = within(popups()[0] ?? document.body).getByRole('button', {
        name: '상담 화면에서 열기',
      });

      fireEvent.mouseMove(body);
      fireEvent.mouseMove(body);

      expect(fake.bridge.setHover.mock.calls).toStrictEqual([[true]]);

      fireEvent.mouseMove(document.body);

      expect(fake.bridge.setHover.mock.calls).toStrictEqual([[true], [false]]);
    });

    it('마우스가 창을 벗어나면 지나가게 되돌린다', async () => {
      const fake = await show(stateOf([card(101)]));

      fireEvent.mouseMove(popups()[0] ?? document.body);
      fireEvent.mouseLeave(document.documentElement);

      expect(fake.bridge.setHover.mock.calls).toStrictEqual([[true], [false]]);
    });
  });
});

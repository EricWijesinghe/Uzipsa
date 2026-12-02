import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { currentUrl } from '../test-app';

import { setUpHistoryApp } from './test-history';

import type { TestApp } from '../test-app';

async function renderHistory(): Promise<TestApp> {
  const app = setUpHistoryApp();
  render(app.element);
  await app.start();
  await screen.findByRole('table');
  return app;
}

function list(): HTMLElement {
  return screen.getByRole('region', { name: '통화 목록' });
}

// 견본의 두 줄: 김상담이 받은 101(010-1234-5678)과 번호를 숨긴 부재중 103.
function answeredRow(): HTMLElement {
  return within(list()).getByRole('row', { name: /010-1234-5678/ });
}

function missedRow(): HTMLElement {
  return within(list()).getByRole('row', { name: /표시 제한/ });
}

function detail(): HTMLElement {
  return screen.getByRole('region', { name: '상세' });
}

function split(): HTMLElement | null {
  return document.querySelector<HTMLElement>('.split');
}

function menuItems(): (string | null)[] {
  return screen.getAllByRole('menuitem').map((item) => item.textContent);
}

describe('수신 기록 — 줄 고르기', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
    // PC 의 날짜를 서버(견본)와 같은 날로 맞춘다. 타이머는 진짜로 둔다.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-10T14:05:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('줄을 누르면 고른 줄로 표시되고 오른쪽에 그 통화의 상세 칸이 열린다', async () => {
    const user = userEvent.setup();
    await renderHistory();

    expect(split()).not.toHaveAttribute('data-detail');
    expect(answeredRow()).toHaveAttribute('aria-selected', 'false');

    await user.click(answeredRow());

    expect(answeredRow()).toHaveAttribute('aria-selected', 'true');
    expect(missedRow()).toHaveAttribute('aria-selected', 'false');
    expect(split()).toHaveAttribute('data-detail', 'open');
    expect(await within(detail()).findByText('010-1234-5678')).toBeInTheDocument();

    await user.click(missedRow());

    expect(answeredRow()).toHaveAttribute('aria-selected', 'false');
    expect(missedRow()).toHaveAttribute('aria-selected', 'true');
    expect(await within(detail()).findByText('발신번호 표시 제한')).toBeInTheDocument();
  });

  describe('키보드', () => {
    it('Tab 으로 표에 들어올 때 초점을 받는 줄은 하나다: 고른 줄, 없으면 첫 줄', async () => {
      const user = userEvent.setup();
      await renderHistory();

      expect(answeredRow()).toHaveAttribute('tabindex', '0');
      expect(missedRow()).toHaveAttribute('tabindex', '-1');

      await user.click(missedRow());

      expect(answeredRow()).toHaveAttribute('tabindex', '-1');
      expect(missedRow()).toHaveAttribute('tabindex', '0');
    });

    it('↓ · ↑ 로 고른 줄을 옮긴다. 고른 줄이 없으면 첫 줄부터, 끝에서는 멈춘다. 초점도 따라간다', async () => {
      const user = userEvent.setup();
      await renderHistory();
      answeredRow().focus();

      await user.keyboard('{ArrowDown}');

      expect(answeredRow()).toHaveAttribute('aria-selected', 'true');
      expect(answeredRow()).toHaveFocus();

      await user.keyboard('{ArrowDown}');

      expect(missedRow()).toHaveAttribute('aria-selected', 'true');
      expect(missedRow()).toHaveFocus();

      await user.keyboard('{ArrowDown}');

      expect(missedRow()).toHaveAttribute('aria-selected', 'true');

      await user.keyboard('{ArrowUp}{ArrowUp}');

      expect(answeredRow()).toHaveAttribute('aria-selected', 'true');
      expect(answeredRow()).toHaveFocus();
      expect(await within(detail()).findByText('010-1234-5678')).toBeInTheDocument();
    });

    it('Alt 나 Ctrl 과 함께 누른 화살표는 줄을 옮기지 않는다', async () => {
      await renderHistory();
      answeredRow().focus();

      fireEvent.keyDown(answeredRow(), { key: 'ArrowDown', altKey: true });
      fireEvent.keyDown(answeredRow(), { key: 'ArrowDown', ctrlKey: true });

      expect(answeredRow()).toHaveAttribute('aria-selected', 'false');
      expect(split()).not.toHaveAttribute('data-detail');
    });

    it('Enter 로 고른 통화를 상담 화면의 탭에서 연다. 고른 줄이 없으면 아무 일도 없다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();
      answeredRow().focus();

      await user.keyboard('{Enter}');

      expect(currentUrl(app.router)).toBe('/history');

      await user.keyboard('{ArrowDown}{Enter}');

      expect(currentUrl(app.router)).toBe('/');
      expect(await screen.findByRole('tab')).toHaveTextContent('광주5678');
    });
  });

  it('두 번 누르면 상담 화면의 탭에서 연다', async () => {
    const user = userEvent.setup();
    const app = await renderHistory();

    await user.dblClick(answeredRow());

    expect(currentUrl(app.router)).toBe('/');
    expect(app.desk.tabs.getState().activeId).toBe(101);
  });

  describe('오른쪽 클릭 메뉴', () => {
    it('상세 보기 · 상담 화면에서 열기 · 번호 복사 · 이 번호 기록 검색을 고른다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();

      fireEvent.contextMenu(answeredRow());
      await screen.findByRole('menu');

      expect(menuItems()).toStrictEqual([
        '상세 보기',
        '상담 화면에서 열기Enter',
        '번호 복사',
        '이 번호 기록 검색',
      ]);

      await user.click(screen.getByRole('menuitem', { name: '상세 보기' }));

      expect(answeredRow()).toHaveAttribute('aria-selected', 'true');
      expect(split()).toHaveAttribute('data-detail', 'open');

      fireEvent.contextMenu(answeredRow());
      await user.click(await screen.findByRole('menuitem', { name: '번호 복사' }));

      await expect(navigator.clipboard.readText()).resolves.toBe('01012345678');
      expect(await screen.findByText('번호를 복사했어요')).toBeInTheDocument();

      fireEvent.contextMenu(answeredRow());
      await user.click(await screen.findByRole('menuitem', { name: /상담 화면에서 열기/ }));

      expect(currentUrl(app.router)).toBe('/');
      expect(app.desk.tabs.getState().activeId).toBe(101);
    });

    it('"이 번호 기록 검색"을 고르면 그 번호의 기록을 검색 화면에서 본다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();

      fireEvent.contextMenu(answeredRow());
      await user.click(await screen.findByRole('menuitem', { name: '이 번호 기록 검색' }));

      expect(currentUrl(app.router)).toBe('/search?callerNumber=01012345678');
    });

    it('번호를 숨긴 전화에는 번호 복사와 이 번호 기록 검색이 없다', async () => {
      await renderHistory();

      fireEvent.contextMenu(missedRow());
      await screen.findByRole('menu');

      expect(menuItems()).toStrictEqual(['상세 보기', '상담 화면에서 열기Enter']);
    });
  });

  describe('창이 좁아 상세 칸이 목록 위에 떠 있을 때', () => {
    beforeEach(() => {
      window.innerWidth = 800;
    });

    it('다른 줄을 누르면 닫히지 않고 그 통화로 바뀐다. 줄이 아닌 바깥을 누르면 닫힌다', async () => {
      const user = userEvent.setup();
      await renderHistory();
      await user.click(answeredRow());
      await within(detail()).findByText('010-1234-5678');
      // 닫혔다 다시 열리는 것(깜박임)도 닫힌 것으로 센다.
      const closed = vi.fn<() => void>();
      const watcher = new MutationObserver(() => {
        if (split()?.hasAttribute('data-detail') === false) {
          closed();
        }
      });
      watcher.observe(split() ?? document.body, { attributes: true });

      await user.click(missedRow());
      watcher.disconnect();

      expect(closed).not.toHaveBeenCalled();
      expect(split()).toHaveAttribute('data-detail', 'open');
      expect(await within(detail()).findByText('발신번호 표시 제한')).toBeInTheDocument();

      await user.click(within(list()).getByRole('columnheader', { name: '시각' }));

      await waitFor(() => {
        expect(split()).not.toHaveAttribute('data-detail');
      });
      expect(missedRow()).toHaveAttribute('aria-selected', 'false');
    });
  });
});

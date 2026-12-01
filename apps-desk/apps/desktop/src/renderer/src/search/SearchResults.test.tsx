import { failure, success } from '@desk/api/testing';
import { formatWhen } from '@desk/ui';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { found, holdAnswers } from '../history/test-history';
import { currentUrl } from '../test-app';

import {
  BY_CALLER,
  KNOWN_CALL,
  KNOWN_GROUP,
  searchRequests,
  setUpSearchApp,
  TWO_GROUPS,
} from './test-search';

import type { TestApp } from '../test-app';
import type { SearchAppOptions } from './test-search';

const NOW = new Date('2026-11-10T14:05:00+09:00');
// 견본의 두 묶음이 마지막으로 전화한 때. 화면에는 PC 의 시간대로 보인다.
const WHEN = formatWhen(new Date('2026-11-10T14:05:00+09:00'), NOW);

async function renderSearch(options: SearchAppOptions = {}): Promise<TestApp> {
  const app = setUpSearchApp(options);
  render(app.element);
  await app.start();
  return app;
}

async function renderResults(path?: string): Promise<TestApp> {
  const app = await renderSearch({ path });
  await screen.findByText('2명');
  return app;
}

function list(): HTMLElement {
  return screen.getByRole('region', { name: '고객 번호별 결과' });
}

// 견본의 두 줄: 010-1234-5678 과 번호를 숨긴 통화의 묶음.
function knownRow(): HTMLElement {
  return within(list()).getByRole('button', { name: /010-1234-5678/ });
}

function hiddenRow(): HTMLElement {
  return within(list()).getByRole('button', { name: /발신번호 표시 제한/ });
}

function part(row: HTMLElement, className: string): Element | null {
  return row.querySelector(`.${className}`);
}

function split(): HTMLElement | null {
  return document.querySelector<HTMLElement>('.split');
}

describe('검색 — 고객 번호별 결과', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
    // PC 의 날짜를 서버(견본)와 같은 날로 맞춘다. 타이머는 진짜로 둔다.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(NOW);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('보이는 것', () => {
    it('번호마다 번호 · 마지막 지역과 받은 사람 · 최근 메모 · 마지막 통화 때 · 건수를 보인다', async () => {
      await renderResults();

      expect(part(knownRow(), 'row__title')).toHaveTextContent('010-1234-5678');
      expect(part(knownRow(), 'group-row__meta')?.textContent).toBe('광주 북구 · 김상담');
      expect(part(knownRow(), 'group-row__memo')).toHaveTextContent('32평 견적 안내');
      expect(part(knownRow(), 'group-row__time')?.textContent).toBe(WHEN);
    });

    it('조건에 맞은 통화가 그 번호의 전체보다 적으면 "맞은 수 / 전체 수"로 적는다', async () => {
      await renderResults();

      expect(part(knownRow(), 'group-row__count')?.textContent).toBe('1 / 3건');
      expect(part(knownRow(), 'group-row__count')?.querySelector('b')).toHaveTextContent('1');
      expect(part(hiddenRow(), 'group-row__count')?.textContent).toBe('1건');
    });

    it('번호를 숨긴 통화는 한 묶음이다. 지역을 모르면 "지역 모름", 메모가 없으면 메모 줄이 없다', async () => {
      await renderResults();

      expect(part(hiddenRow(), 'row__title')?.textContent).toBe('발신번호 표시 제한');
      expect(part(hiddenRow(), 'group-row__meta')?.textContent).toBe('지역 모름');
      expect(part(hiddenRow(), 'group-row__memo')).toBeNull();
    });

    it('머리에는 찾는 글자(없으면 "최근 고객")와 찾은 번호의 수를 적는다', async () => {
      await renderResults();

      expect(list().querySelector('.pane-head')?.textContent).toBe('최근 고객2명');
    });

    it('번호의 일부로 찾았으면 번호에서, 글자로 찾았으면 메모에서 찾은 글자를 표시한다', async () => {
      const app = await renderResults('/search?q=5678');

      expect(list().querySelector('.pane-head')?.textContent).toBe('“5678”2명');
      expect(part(knownRow(), 'row__title')?.querySelector('mark')).toHaveTextContent('5678');
      expect(part(knownRow(), 'group-row__memo')?.querySelector('mark')).toBeNull();

      app.search.search({ q: '견적', callerNumber: null });

      await waitFor(() => {
        expect(part(knownRow(), 'group-row__memo')?.querySelector('mark')).toHaveTextContent(
          '견적',
        );
      });
      expect(part(knownRow(), 'row__title')?.querySelector('mark')).toBeNull();
    });

    it('가장 최근 통화에 메모가 없으면, 메모가 있는 통화 가운데 가장 최근 것을 보인다', async () => {
      const calls = [
        { ...KNOWN_CALL, callId: 105, memo: null },
        { ...KNOWN_CALL, callId: 104, memo: '' },
        { ...KNOWN_CALL, callId: 101, memo: '지난번 메모' },
      ];
      await renderSearch({ answer: () => success(found([{ ...KNOWN_GROUP, calls }])) });

      expect(await within(list()).findByText('지난번 메모')).toBeInTheDocument();
    });

    it('메모가 여러 줄이면 첫 줄만 보인다', async () => {
      const calls = [{ ...KNOWN_CALL, memo: '첫 줄\n둘째 줄' }];
      await renderSearch({ answer: () => success(found([{ ...KNOWN_GROUP, calls }])) });

      expect(await within(list()).findByText('첫 줄')).toBeInTheDocument();
      expect(within(list()).queryByText(/둘째 줄/)).toBeNull();
    });
  });

  describe('받아 오기', () => {
    it('찾은 것이 없으면 "찾은 기록 없음"과 0명을 보인다', async () => {
      await renderSearch({ answer: () => success(found([])) });

      expect(await within(list()).findByText('찾은 기록 없음')).toBeInTheDocument();
      expect(list().querySelector('.pane-head__meta')).toHaveTextContent('0명');
      expect(list().querySelector('.pager')).toHaveTextContent(/^0명$/);
    });

    it('찾는 동안에는 찾는 중이라고 보이고, 번호 수와 쪽 넘기기는 없다', async () => {
      const held = holdAnswers();
      await renderSearch({ answer: held.responder });

      expect(within(list()).getByRole('status', { name: '불러오는 중' })).toBeInTheDocument();
      expect(list().querySelector('.pane-head__meta')).toBeNull();
      expect(list().querySelector('.pager')).toBeNull();

      held.answer(success(found(TWO_GROUPS)));

      expect(await screen.findByText('2명')).toBeInTheDocument();
      expect(within(list()).queryByRole('status')).toBeNull();
    });

    it('받지 못하면 못 받았다고 알리고, "다시 불러오기"를 누르면 다시 찾는다', async () => {
      const user = userEvent.setup();
      const app = await renderSearch({ answer: () => failure(503, 'INTERNAL_SERVER_ERROR') });

      expect(await within(list()).findByRole('alert')).toHaveTextContent(
        '기록을 불러오지 못했어요',
      );
      expect(list().querySelector('.pager')).toBeNull();

      app.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS)));
      await user.click(within(list()).getByRole('button', { name: '다시 불러오기' }));

      expect(await screen.findByText('2명')).toBeInTheDocument();
      expect(within(list()).queryByRole('alert')).toBeNull();
    });

    it('조건을 바꿔 받지 못한 동안에는 오른쪽 칸을 닫아 두고, 다시 받으면 고른 번호를 다시 보인다', async () => {
      const user = userEvent.setup();
      const app = await renderResults();
      await user.click(knownRow());
      app.server.on('GET', BY_CALLER, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      await user.click(screen.getByRole('radio', { name: '7일' }));

      expect(await within(list()).findByRole('alert')).toBeInTheDocument();
      expect(split()).not.toHaveAttribute('data-detail');

      app.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS)));
      await user.click(within(list()).getByRole('button', { name: '다시 불러오기' }));

      await waitFor(() => {
        expect(split()).toHaveAttribute('data-detail', 'open');
      });
      expect(knownRow()).toHaveAttribute('aria-current', 'true');
    });

    it('50명을 넘으면 쪽으로 넘긴다. 몇 번째부터 몇 번째까지인지와 전체 수를 적는다', async () => {
      const user = userEvent.setup();
      const app = await renderSearch({
        answer: (request) =>
          success(found(TWO_GROUPS, { page: Number(request.query.get('page')), total: 120 })),
      });
      await screen.findByText('120명');
      const pager = (): Element | null => list().querySelector('.pager');

      expect(pager()).toHaveTextContent('1–50 / 120명');
      expect(within(list()).getByRole('button', { name: '이전 쪽' })).toBeDisabled();

      await user.click(within(list()).getByRole('button', { name: '다음 쪽' }));

      await waitFor(() => {
        expect(pager()).toHaveTextContent('51–100 / 120명');
      });
      expect(searchRequests(app.server).at(-1)).toMatchObject({ page: '1' });
    });
  });

  describe('고르기', () => {
    it('번호를 누르면 고른 줄로 표시되고 오른쪽에 그 번호의 통화가 열린다', async () => {
      const user = userEvent.setup();
      await renderResults();

      expect(split()).not.toHaveAttribute('data-detail');

      await user.click(knownRow());

      expect(knownRow()).toHaveAttribute('aria-current', 'true');
      expect(hiddenRow()).not.toHaveAttribute('aria-current');
      expect(split()).toHaveAttribute('data-detail', 'open');
      expect(
        within(screen.getByRole('region', { name: '상세' })).getByRole('heading', {
          name: '010-1234-5678',
        }),
      ).toBeInTheDocument();
    });

    it('글자나 번호로 찾아 들어오면 첫 번호가 골라져 있다. 최근 고객에서는 고르지 않는다', async () => {
      await renderResults('/search?q=5678');

      await waitFor(() => {
        expect(knownRow()).toHaveAttribute('aria-current', 'true');
      });
      expect(split()).toHaveAttribute('data-detail', 'open');
    });

    it('↓ · ↑ 로 고른 번호를 옮긴다. 고른 번호가 없으면 첫 번호부터, 끝에서는 멈춘다. 초점도 따라간다', async () => {
      const user = userEvent.setup();
      await renderResults();
      knownRow().focus();

      await user.keyboard('{ArrowDown}');

      expect(knownRow()).toHaveAttribute('aria-current', 'true');

      await user.keyboard('{ArrowDown}');

      expect(hiddenRow()).toHaveAttribute('aria-current', 'true');
      expect(hiddenRow()).toHaveFocus();

      await user.keyboard('{ArrowDown}');

      expect(hiddenRow()).toHaveAttribute('aria-current', 'true');

      await user.keyboard('{ArrowUp}');

      expect(knownRow()).toHaveAttribute('aria-current', 'true');
      expect(knownRow()).toHaveFocus();
    });

    it('Alt 나 Ctrl 과 함께 누른 화살표는 옮기지 않는다', async () => {
      await renderResults();
      knownRow().focus();

      fireEvent.keyDown(knownRow(), { key: 'ArrowDown', altKey: true });
      fireEvent.keyDown(knownRow(), { key: 'ArrowDown', ctrlKey: true });

      expect(split()).not.toHaveAttribute('data-detail');
    });
  });

  describe('오른쪽 클릭 메뉴', () => {
    it('번호 복사를 고르면 번호를 복사하고 알린다', async () => {
      const user = userEvent.setup();
      await renderResults();

      fireEvent.contextMenu(knownRow());
      await screen.findByRole('menu');

      expect(screen.getAllByRole('menuitem').map((item) => item.textContent)).toStrictEqual([
        '번호 복사',
        '이 번호만 보기',
      ]);

      await user.click(screen.getByRole('menuitem', { name: '번호 복사' }));

      await expect(navigator.clipboard.readText()).resolves.toBe('01012345678');
      expect(await screen.findByText('번호를 복사했어요')).toBeInTheDocument();
    });

    it('"이 번호만 보기"를 고르면 번호 조건이 붙고 주소에도 남는다', async () => {
      const user = userEvent.setup();
      const app = await renderResults('/search?q=견적');

      fireEvent.contextMenu(knownRow());
      await user.click(await screen.findByRole('menuitem', { name: '이 번호만 보기' }));

      await waitFor(() => {
        expect(searchRequests(app.server).at(-1)).toMatchObject({
          q: '견적',
          callerNumber: '01012345678',
        });
      });
      expect(document.querySelector('.filter-chip')).toHaveTextContent('고객 번호 010-1234-5678');
      expect(currentUrl(app.router)).toBe(
        `/search?q=${encodeURIComponent('견적')}&callerNumber=01012345678`,
      );
    });

    it('번호를 숨긴 묶음에는 메뉴가 없다', async () => {
      await renderResults();

      fireEvent.contextMenu(hiddenRow());

      expect(screen.queryByRole('menu')).toBeNull();
    });
  });

  describe('창이 좁아 오른쪽 칸이 목록 위에 떠 있을 때', () => {
    beforeEach(() => {
      window.innerWidth = 800;
    });

    it('다른 번호를 누르면 닫히지 않고 그 번호로 바뀐다', async () => {
      const user = userEvent.setup();
      await renderResults();
      await user.click(knownRow());
      const closed = vi.fn<() => void>();
      const watcher = new MutationObserver(() => {
        if (split()?.hasAttribute('data-detail') === false) {
          closed();
        }
      });
      watcher.observe(split() ?? document.body, { attributes: true });

      await user.click(hiddenRow());
      watcher.disconnect();

      expect(closed).not.toHaveBeenCalled();
      expect(hiddenRow()).toHaveAttribute('aria-current', 'true');
    });
  });
});

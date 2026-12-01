import { act, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { searchRequests, setUpSearchApp } from '../search/test-search';
import { currentUrl } from '../test-app';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

// 오늘(2026-11-10)까지 30일.
const MONTH = { from: '2026-10-12', to: '2026-11-10' };

interface Rendered {
  readonly app: TestApp;
  readonly user: UserEvent;
}

async function renderSearch(path?: string): Promise<Rendered> {
  const app = setUpSearchApp({ path });
  render(app.element);
  await app.start();
  await screen.findByText('2명');
  return { app, user: userEvent.setup() };
}

function toolbar(): HTMLElement {
  const element = document.querySelector<HTMLElement>('.toolbar');
  if (element === null) {
    throw new Error('도구 줄이 그려지지 않았다');
  }
  return element;
}

function searchBox(): HTMLElement {
  return screen.getByRole('searchbox', { name: '번호나 메모로 검색' });
}

function lastRequest(app: TestApp): Record<string, string> | undefined {
  return searchRequests(app.server).at(-1);
}

async function expectAsked(app: TestApp, asked: Record<string, string>): Promise<void> {
  await waitFor(() => {
    expect(lastRequest(app)).toStrictEqual({ ...asked, page: '0', size: '50' });
  });
}

describe('검색', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
    // PC 의 날짜를 서버(견본)와 같은 날로 맞춘다. 타이머는 진짜로 둔다.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-10T14:05:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('찾는 글자와 번호 조건', () => {
    it('왼쪽 메뉴로 들어오면 최근 30일에 전화한 고객을 본다', async () => {
      const { app } = await renderSearch();

      expect(lastRequest(app)).toStrictEqual({ ...MONTH, page: '0', size: '50' });
      expect(screen.getByText('최근 고객')).toBeInTheDocument();
      expect(searchBox()).toHaveValue('');
      expect(currentUrl(app.router)).toBe('/search');
    });

    it('주소에 찾는 글자가 있으면 그 글자로 찾고, 제목 줄 검색 칸에도 보인다', async () => {
      const { app } = await renderSearch('/search?q=5678');

      expect(lastRequest(app)).toStrictEqual({ ...MONTH, q: '5678', page: '0', size: '50' });
      expect(screen.getByText('“5678”')).toBeInTheDocument();
      expect(searchBox()).toHaveValue('5678');
    });

    it('주소에 번호 조건이 있으면 그 번호의 기록만 찾고, 도구 줄에 조건이 붙는다', async () => {
      const { app } = await renderSearch('/search?callerNumber=01012345678');

      expect(lastRequest(app)).toMatchObject({ callerNumber: '01012345678' });
      expect(toolbar().querySelector('.filter-chip')).toHaveTextContent('고객 번호 010-1234-5678');
    });

    it('번호 조건을 지우면 주소에서도 지우고 다시 찾는다', async () => {
      const { app, user } = await renderSearch('/search?q=견적&callerNumber=01012345678');

      await user.click(within(toolbar()).getByRole('button', { name: '번호 조건 지우기' }));

      await expectAsked(app, { ...MONTH, q: '견적' });
      expect(toolbar().querySelector('.filter-chip')).toBeNull();
      expect(currentUrl(app.router)).toBe(`/search?q=${encodeURIComponent('견적')}`);
    });

    it('제목 줄에서 찾으면 그 글자로 찾고 번호 조건은 풀린다', async () => {
      const { app, user } = await renderSearch('/search?callerNumber=01012345678');

      await user.type(searchBox(), '견적{Enter}');

      await expectAsked(app, { ...MONTH, q: '견적' });
      expect(currentUrl(app.router)).toBe(`/search?q=${encodeURIComponent('견적')}`);
      expect(toolbar().querySelector('.filter-chip')).toBeNull();
    });

    it('검색 칸을 비우고 Enter 를 누르면 최근 고객으로 돌아가고 주소에서도 지운다', async () => {
      const { app, user } = await renderSearch('/search?q=5678');

      await user.clear(searchBox());
      await user.type(searchBox(), '{Enter}');

      await expectAsked(app, MONTH);
      expect(currentUrl(app.router)).toBe('/search');
      expect(screen.getByText('최근 고객')).toBeInTheDocument();
    });

    it('검색 칸은 서버가 받는 길이(50자)까지만 받는다', async () => {
      await renderSearch();

      expect(searchBox()).toHaveAttribute('maxlength', '50');
    });
  });

  describe('기간과 거름', () => {
    it('기간을 7일 · 전체로 바꾸면 그 기간으로 다시 찾는다', async () => {
      const { app, user } = await renderSearch();
      const period = within(toolbar()).getByRole('radiogroup', { name: '기간' });

      expect(within(period).getByRole('radio', { name: '30일' })).toBeChecked();

      await user.click(within(period).getByRole('radio', { name: '7일' }));

      await expectAsked(app, { from: '2026-11-04', to: '2026-11-10' });

      await user.click(within(period).getByRole('radio', { name: '전체' }));

      await expectAsked(app, {});
    });

    it('"내가 받은 전화"와 브랜드 · 지역 · 유입 경로 · 받은 사람으로 거른다', async () => {
      const { app, user } = await renderSearch();
      const choose = async (filter: string, option: string): Promise<void> => {
        await user.click(within(toolbar()).getByRole('button', { name: new RegExp(`^${filter}`) }));
        await user.click(await screen.findByRole('menuitemradio', { name: option }));
      };

      await user.click(within(toolbar()).getByRole('button', { name: '내가 받은 전화' }));
      await choose('브랜드', '브랜드 미확인');
      await choose('지역', '목포');
      await choose('유입 경로', '당근');
      await choose('받은 사람', '이상담');

      await expectAsked(app, {
        ...MONTH,
        mine: 'true',
        unbranded: 'true',
        regionId: 'mokpo',
        inflowSourceId: '6',
        answeredByUserId: '00000000-0000-7000-8000-000000000004',
      });
      expect(within(toolbar()).getByRole('button', { name: /^브랜드/ })).toHaveTextContent(
        '브랜드 브랜드 미확인',
      );
    });
  });

  it('다른 화면에 갔다가 왼쪽 메뉴로 돌아오면 보던 검색이 남는다 — 주소 · 검색 칸 · 기간', async () => {
    const { app, user } = await renderSearch('/search?q=5678');
    await user.click(screen.getByRole('radio', { name: '전체' }));
    await expectAsked(app, { q: '5678' });
    const asked = searchRequests(app.server).length;

    await act(async () => app.router.navigate('/'));

    expect(searchBox()).toHaveValue('');

    await act(async () => app.router.navigate('/search'));
    await screen.findByText('“5678”');

    expect(currentUrl(app.router)).toBe('/search?q=5678');
    expect(searchBox()).toHaveValue('5678');
    expect(screen.getByRole('radio', { name: '전체' })).toBeChecked();
    // 새 통화나 고친 메모가 있을 수 있어 들어올 때 다시 찾는다.
    await waitFor(() => {
      expect(searchRequests(app.server)).toHaveLength(asked + 1);
    });
    expect(lastRequest(app)).toStrictEqual({ q: '5678', page: '0', size: '50' });
  });
});

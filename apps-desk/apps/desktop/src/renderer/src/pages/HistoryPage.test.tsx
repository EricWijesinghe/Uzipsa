import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { BRAND_LIST } from '../desk/test-desk';
import { historyRequests, setUpHistoryApp } from '../history/test-history';
import { currentUrl } from '../test-app';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

const TODAY = { from: '2026-11-10', to: '2026-11-10' };

async function renderHistory(path?: string): Promise<TestApp> {
  const app = setUpHistoryApp({ path });
  render(app.element);
  await app.start();
  await screen.findByRole('table');
  return app;
}

function toolbar(): HTMLElement {
  const element = document.querySelector<HTMLElement>('.toolbar');
  if (element === null) {
    throw new Error('도구 줄이 그려지지 않았다');
  }
  return element;
}

function dates(): HTMLElement {
  return within(toolbar()).getByRole('group', { name: '날짜' });
}

function lastRequest(app: TestApp): Record<string, string> | undefined {
  return historyRequests(app.server).at(-1);
}

async function expectAsked(app: TestApp, asked: Record<string, string>): Promise<void> {
  await waitFor(() => {
    expect(lastRequest(app)).toStrictEqual({ ...asked, page: '0', size: '50' });
  });
}

// 거름 단추를 눌러 메뉴에서 하나를 고른다.
async function choose(user: UserEvent, filter: string, option: string): Promise<void> {
  await user.click(within(toolbar()).getByRole('button', { name: new RegExp(`^${filter}`) }));
  await user.click(await screen.findByRole('menuitemradio', { name: option }));
}

describe('수신 기록', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
    // PC 의 날짜를 서버(견본)와 같은 날로 맞춘다. 타이머는 진짜로 둔다.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-10T14:05:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('날짜', () => {
    it('왼쪽 메뉴로 들어오면 오늘 하루를 보고, 주소에 날짜를 적지 않는다', async () => {
      const app = await renderHistory();

      expect(lastRequest(app)).toStrictEqual({ ...TODAY, page: '0', size: '50' });
      expect(dates()).toHaveTextContent('11월 10일 (화)오늘');
      expect(currentUrl(app.router)).toBe('/history');
    });

    it('주소에 날짜가 있으면 그날을 본다', async () => {
      const app = await renderHistory('/history?date=2026-11-05');

      expect(lastRequest(app)).toMatchObject({ from: '2026-11-05', to: '2026-11-05' });
      expect(dates()).toHaveTextContent('11월 5일 (목)');
      expect(currentUrl(app.router)).toBe('/history?date=2026-11-05');
    });

    it('주소에 기간이 있으면 그 기간을 본다', async () => {
      const app = await renderHistory('/history?from=2026-11-04&to=2026-11-10');

      expect(lastRequest(app)).toMatchObject({ from: '2026-11-04', to: '2026-11-10' });
      expect(dates()).toHaveTextContent('11월 4일 ~ 11월 10일최근 7일');
    });

    it.each([
      ['없는 날짜', '/history?date=2026-02-30'],
      ['오늘 뒤의 날짜', '/history?date=2026-11-11'],
      ['거꾸로 된 기간', '/history?from=2026-11-10&to=2026-11-04'],
      ['한쪽만 있는 기간', '/history?from=2026-11-04'],
    ])('주소의 날짜가 %s면 오늘을 보고 주소에서 지운다', async (_, path) => {
      const app = await renderHistory(path);

      expect(lastRequest(app)).toMatchObject(TODAY);
      expect(currentUrl(app.router)).toBe('/history');
    });

    it('전날 · 다음 날 단추로 옮기고, 고른 날짜를 주소에 남긴다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();

      await user.click(within(dates()).getByRole('button', { name: '전날' }));

      await expectAsked(app, { from: '2026-11-09', to: '2026-11-09' });
      expect(dates()).toHaveTextContent('11월 9일 (월)어제');
      expect(currentUrl(app.router)).toBe('/history?date=2026-11-09');

      await user.click(within(dates()).getByRole('button', { name: '다음 날' }));

      await expectAsked(app, TODAY);
      expect(currentUrl(app.router)).toBe('/history');
      expect(within(dates()).getByRole('button', { name: '다음 날' })).toBeDisabled();
    });

    it('달력에서 기간을 고르면 주소에 양 끝을 적는다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();

      await user.click(within(dates()).getByRole('button', { name: /11월 10일/ }));
      await user.click(await screen.findByRole('button', { name: '최근 7일' }));

      await expectAsked(app, { from: '2026-11-04', to: '2026-11-10' });
      expect(currentUrl(app.router)).toBe('/history?from=2026-11-04&to=2026-11-10');
    });

    it('Alt+← 로 전날, Alt+→ 로 다음 날로 간다. 오늘에서는 더 가지 않는다', async () => {
      const app = await renderHistory();

      fireEvent.keyDown(document, { key: 'ArrowLeft', altKey: true });
      fireEvent.keyDown(document, { key: 'ArrowLeft', altKey: true });

      await expectAsked(app, { from: '2026-11-08', to: '2026-11-08' });

      fireEvent.keyDown(document, { key: 'ArrowRight', altKey: true });
      fireEvent.keyDown(document, { key: 'ArrowRight', altKey: true });
      fireEvent.keyDown(document, { key: 'ArrowRight', altKey: true });

      await expectAsked(app, TODAY);
      expect(currentUrl(app.router)).toBe('/history');
    });

    it('Alt 없이 누른 화살표나 Ctrl 을 같이 누른 것은 날짜를 옮기지 않는다', async () => {
      const app = await renderHistory();
      const asked = historyRequests(app.server).length;

      fireEvent.keyDown(document, { key: 'ArrowLeft' });
      fireEvent.keyDown(document, { key: 'ArrowLeft', altKey: true, ctrlKey: true });

      expect(app.history.getState().range).toStrictEqual(TODAY);
      expect(historyRequests(app.server)).toHaveLength(asked);
    });

    it('기간을 보다가 Alt+← 를 누르면 그 길이만큼 앞으로 간다', async () => {
      const app = await renderHistory('/history?from=2026-11-04&to=2026-11-10');

      fireEvent.keyDown(document, { key: 'ArrowLeft', altKey: true });

      await expectAsked(app, { from: '2026-10-28', to: '2026-11-03' });
      expect(currentUrl(app.router)).toBe('/history?from=2026-10-28&to=2026-11-03');
    });
  });

  describe('거름', () => {
    it('"내가 받은 전화"를 켜면 내가 받은 통화만 묻는다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();
      const mine = within(toolbar()).getByRole('button', { name: '내가 받은 전화' });

      await user.click(mine);

      await expectAsked(app, { ...TODAY, mine: 'true' });
      expect(mine).toHaveAttribute('aria-pressed', 'true');

      await user.click(mine);

      await expectAsked(app, TODAY);
    });

    it('상태를 고르면 그 상태만 묻고, 단추에 고른 것을 적는다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();
      const status = within(toolbar()).getByRole('button', { name: '상태' });

      expect(status).toHaveAttribute('data-set', 'false');

      await user.click(status);

      expect(
        (await screen.findAllByRole('menuitemradio')).map((option) => option.textContent),
      ).toStrictEqual(['전체', '받음', '부재중', '결과 미확인']);
      expect(screen.getByRole('menuitemradio', { name: '전체' })).toBeChecked();

      await user.click(screen.getByRole('menuitemradio', { name: '부재중' }));

      await expectAsked(app, { ...TODAY, status: 'MISSED' });
      expect(status).toHaveTextContent('상태 부재중');
      expect(status).toHaveAttribute('data-set', 'true');
    });

    it('브랜드는 서버의 브랜드와 "브랜드 미확인" 가운데서 고른다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();

      await choose(user, '브랜드', '브랜드 미확인');
      await expectAsked(app, { ...TODAY, unbranded: 'true' });

      await choose(user, '브랜드', '나브랜드');
      await expectAsked(app, { ...TODAY, brandId: '2' });

      expect(within(toolbar()).getByRole('button', { name: /^브랜드/ })).toHaveTextContent(
        '브랜드 나브랜드',
      );
    });

    it('지역 · 유입 경로 · 받은 사람으로 거른다. 받은 사람에는 그만둔 사람도 있다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();

      await choose(user, '지역', '목포');
      await choose(user, '유입 경로', '당근');
      await choose(user, '받은 사람', '이상담');

      await expectAsked(app, {
        ...TODAY,
        regionId: 'mokpo',
        inflowSourceId: '6',
        answeredByUserId: '00000000-0000-7000-8000-000000000004',
      });
      expect(
        ['지역', '유입 경로', '받은 사람'].map(
          (filter) =>
            within(toolbar()).getByRole('button', { name: new RegExp(`^${filter}`) }).textContent,
        ),
      ).toStrictEqual(['지역 목포', '유입 경로 당근', '받은 사람 이상담']);
    });

    it('거름 메뉴를 열 때마다 고를 것들을 다시 받는다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();
      const asked = app.server.count('GET', BRAND_LIST);

      await user.click(within(toolbar()).getByRole('button', { name: '브랜드' }));
      await screen.findByRole('menuitemradio', { name: '나브랜드' });

      expect(app.server.count('GET', BRAND_LIST)).toBe(asked + 1);
    });

    it('번호나 메모의 글자를 치면 잠깐 쉬었다가 마지막 글자로 한 번 묻는다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();
      const query = within(toolbar()).getByRole('searchbox', { name: '번호나 메모로 거르기' });

      await user.type(query, '5678');

      expect(query).toHaveValue('5678');
      // 서버가 받는 길이를 넘겨 치지 못한다.
      expect(query).toHaveAttribute('maxlength', '50');
      await expectAsked(app, { ...TODAY, q: '5678' });
      expect(
        historyRequests(app.server)
          .map((request) => request['q'])
          .filter((asked) => asked !== undefined),
      ).toStrictEqual(['5678']);
    });

    it('거른 것이 있을 때만 "초기화"가 보이고, 누르면 다 지운다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory();

      expect(within(toolbar()).queryByRole('button', { name: '초기화' })).toBeNull();

      await choose(user, '상태', '부재중');
      await user.click(within(toolbar()).getByRole('button', { name: '내가 받은 전화' }));
      await user.type(within(toolbar()).getByRole('searchbox'), '56');
      await expectAsked(app, { ...TODAY, status: 'MISSED', mine: 'true', q: '56' });

      await user.click(within(toolbar()).getByRole('button', { name: '초기화' }));

      await expectAsked(app, TODAY);
      expect(within(toolbar()).getByRole('searchbox')).toHaveValue('');
      expect(within(toolbar()).getByRole('button', { name: '상태' })).toBeInTheDocument();
      expect(within(toolbar()).queryByRole('button', { name: '초기화' })).toBeNull();
    });
  });

  it('다른 화면에 갔다 와도 보던 날짜와 거름이 남는다', async () => {
    const user = userEvent.setup();
    const app = await renderHistory('/history?date=2026-11-05');
    await choose(user, '상태', '부재중');
    await expectAsked(app, { from: '2026-11-05', to: '2026-11-05', status: 'MISSED' });
    const asked = historyRequests(app.server).length;

    await act(async () => app.router.navigate('/'));
    await act(async () => app.router.navigate('/history'));
    await screen.findByRole('table');

    // 고쳐진 것이 있을 수 있어 들어올 때 다시 받는다.
    await waitFor(() => {
      expect(historyRequests(app.server)).toHaveLength(asked + 1);
    });
    expect(lastRequest(app)).toMatchObject({ from: '2026-11-05', status: 'MISSED' });
    expect(currentUrl(app.router)).toBe('/history?date=2026-11-05');
    expect(within(toolbar()).getByRole('button', { name: /^상태/ })).toHaveTextContent(
      '상태 부재중',
    );
  });
});

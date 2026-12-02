import { failure, success } from '@desk/api/testing';
import { formatWhen } from '@desk/ui';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MEMO_SAVE_DELAY_MS } from '../desk/memo-store';
import { TWO_CALLS } from '../desk/test-desk';
import { currentUrl } from '../test-app';

import {
  ANSWERED_DETAIL,
  DETAIL_101,
  found,
  historyRequests,
  holdAnswers,
  MISSED_DETAIL,
  setUpHistoryApp,
} from './test-history';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

// 저장은 입력을 쉰 뒤에 간다.
const MEMO_SAVE_WAIT_MS = MEMO_SAVE_DELAY_MS + 1_000;

const [, MISSED] = TWO_CALLS;
const NOW = new Date('2026-11-10T14:05:00+09:00');
// 견본의 101 이 들어온 때. 화면에는 PC 의 시간대로 보인다.
const WHEN = formatWhen(new Date('2026-11-10T14:05:00+09:00'), NOW);

interface Rendered {
  readonly app: TestApp;
  readonly user: UserEvent;
}

async function renderHistory(): Promise<Rendered> {
  const app = setUpHistoryApp();
  render(app.element);
  await app.start();
  await screen.findByRole('table');
  return { app, user: userEvent.setup() };
}

function list(): HTMLElement {
  return screen.getByRole('region', { name: '통화 목록' });
}

function answeredRow(): HTMLElement {
  return within(list()).getByRole('row', { name: /010-1234-5678/ });
}

function missedRow(): HTMLElement {
  return within(list()).getByRole('row', { name: /표시 제한/ });
}

function pane(): HTMLElement {
  return screen.getByRole('region', { name: '상세' });
}

function part(className: string): Element | null {
  return pane().querySelector(`.${className}`);
}

// 김상담이 받은 101 을 골라 상세까지 받은 화면.
async function answeredOpen(): Promise<Rendered> {
  const rendered = await renderHistory();
  await rendered.user.click(answeredRow());
  await within(pane()).findByText('010-1234-5678');
  return rendered;
}

// 번호를 숨기고 건, 브랜드를 모르는 부재중 103 을 골라 상세까지 받은 화면.
async function missedOpen(): Promise<Rendered> {
  const rendered = await renderHistory();
  await rendered.user.click(missedRow());
  await within(pane()).findByText('발신번호 표시 제한');
  return rendered;
}

describe('수신 기록 — 상세 칸', () => {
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
    it('상태 · 시각 · 통화 시간, 브랜드 · 지역, 유입 경로 · 050, 번호와 몇 번째 문의인지를 보인다', async () => {
      await answeredOpen();

      expect(within(pane()).getByRole('heading', { name: '통화 상세' })).toBeInTheDocument();
      expect(part('detail__status')?.textContent).toBe(`받음${WHEN} · 3분 2초`);
      expect(part('ident__hero')).toHaveClass('ident__hero--m');
      expect(part('ident__hero')).toHaveTextContent('가브랜드광주북구');
      expect(part('ident__sub')).toHaveTextContent('네이버0507-1234-5678');
      expect(part('detail__caller')).toHaveTextContent('010-1234-56784번째 문의');
    });

    it('메모 · 통화 정보 · 울린 순서 · 녹취가 이어진다. 빠른 태그는 없다', async () => {
      await answeredOpen();

      expect(within(pane()).getByRole('textbox', { name: '메모' })).toHaveValue('32평 견적 안내');
      expect(
        within(pane())
          .getAllByRole('heading', { level: 3 })
          .map((heading) => heading.textContent),
      ).toStrictEqual(['메모', '통화 정보', '울린 순서', '녹취']);
      expect(within(pane()).queryByRole('group', { name: '빠른 태그' })).toBeNull();
    });

    it('맨 아래의 "이 번호 기록"을 누르면 그 번호의 기록을 검색 화면에서 본다', async () => {
      const { app, user } = await answeredOpen();

      await user.click(within(pane()).getByRole('link', { name: '이 번호 기록 4건' }));

      expect(currentUrl(app.router)).toBe('/search?callerNumber=01012345678');
    });

    it('이 번호로 처음 온 전화는 "첫 문의"다', async () => {
      const { app, user } = await renderHistory();
      app.server.on('GET', DETAIL_101, () => success({ ...ANSWERED_DETAIL, sameCallerCount: 0 }));

      await user.click(answeredRow());

      expect(await within(pane()).findByText('첫 문의')).toBeInTheDocument();
    });

    it('지역은 아는데 유입 경로를 모르면 "유입 경로 없음"이라고 적는다', async () => {
      const { app, user } = await renderHistory();
      app.server.on('GET', DETAIL_101, () =>
        success({ ...ANSWERED_DETAIL, inflowSourceId: null, inflowSourceName: null }),
      );

      await user.click(answeredRow());
      await within(pane()).findByText('010-1234-5678');

      expect(part('ident__sub')).toHaveTextContent('유입 경로 없음0507-1234-5678');
    });

    it('번호를 숨기고 건, 브랜드를 모르는 부재중: 브랜드 정하기 · 지역 모름 · 발신번호 표시 제한', async () => {
      await missedOpen();

      expect(part('detail__status')?.textContent).toBe(`부재중${WHEN}`);
      expect(part('ident__hero')).toHaveTextContent('브랜드 정하기지역 모름');
      expect(part('ident__sub')).toBeEmptyDOMElement();
      expect(part('detail__caller')?.textContent).toBe('발신번호 표시 제한');
      expect(within(pane()).queryByRole('button', { name: '번호 복사' })).toBeNull();
      expect(within(pane()).queryByRole('button', { name: '고치기' })).toBeNull();
      expect(within(pane()).queryByRole('link')).toBeNull();
    });
  });

  describe('받아 오기', () => {
    it('받는 동안에는 받는 중이라고 보이고, 머리 줄에는 닫기만 있다', async () => {
      const { app, user } = await renderHistory();
      const held = holdAnswers();
      app.server.on('GET', DETAIL_101, held.responder);

      await user.click(answeredRow());

      expect(within(pane()).getByRole('status', { name: '불러오는 중' })).toBeInTheDocument();
      expect(
        within(pane())
          .getAllByRole('button')
          .map((button) => button.getAttribute('aria-label')),
      ).toStrictEqual(['상세 닫기']);

      held.answer(success(ANSWERED_DETAIL));

      expect(await within(pane()).findByText('010-1234-5678')).toBeInTheDocument();
      expect(within(pane()).queryByRole('status')).toBeNull();
    });

    it('받지 못하면 못 받았다고 알리고, "다시 불러오기"를 누르면 다시 받는다', async () => {
      const { app, user } = await renderHistory();
      app.server.on('GET', DETAIL_101, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      await user.click(answeredRow());

      expect(await within(pane()).findByRole('alert')).toHaveTextContent(
        '통화를 불러오지 못했어요',
      );

      app.server.on('GET', DETAIL_101, () => success(ANSWERED_DETAIL));
      await user.click(within(pane()).getByRole('button', { name: '다시 불러오기' }));

      expect(await within(pane()).findByText('010-1234-5678')).toBeInTheDocument();
      expect(within(pane()).queryByRole('alert')).toBeNull();
    });
  });

  describe('머리 줄', () => {
    it('번호 복사를 누르면 번호를 복사하고 알린다', async () => {
      const { user } = await answeredOpen();

      await user.click(within(pane()).getByRole('button', { name: '번호 복사' }));

      await expect(navigator.clipboard.readText()).resolves.toBe('01012345678');
      expect(await screen.findByText('번호를 복사했어요')).toBeInTheDocument();
    });

    it('"상담 화면에서 열기"를 누르면 상담 화면의 탭으로 연다', async () => {
      const { app, user } = await answeredOpen();

      await user.click(within(pane()).getByRole('button', { name: '상담 화면에서 열기' }));

      expect(currentUrl(app.router)).toBe('/');
      expect(app.desk.tabs.getState().activeId).toBe(101);
    });

    it('닫기 단추나 Esc 로 닫는다. 고른 줄 표시도 지워진다', async () => {
      const { user } = await answeredOpen();

      await user.click(within(pane()).getByRole('button', { name: '상세 닫기' }));

      expect(document.querySelector('.split')).not.toHaveAttribute('data-detail');
      expect(answeredRow()).toHaveAttribute('aria-selected', 'false');

      await user.click(answeredRow());
      await within(pane()).findByText('010-1234-5678');
      await user.keyboard('{Escape}');

      expect(document.querySelector('.split')).not.toHaveAttribute('data-detail');
      expect(answeredRow()).toHaveAttribute('aria-selected', 'false');
    });
  });

  describe('고치기', () => {
    it('메모를 쓰면 저장하고, 표의 그 줄에도 보인다', async () => {
      const { app, user } = await answeredOpen();
      app.server.on('PUT', '/v1/desk/calls/101/memo', () =>
        success({ ...ANSWERED_DETAIL.memo, content: '40평으로 다시 안내' }),
      );
      const memo = within(pane()).getByRole('textbox', { name: '메모' });

      await user.clear(memo);
      await user.type(memo, '40평으로 다시 안내');

      await waitFor(
        () => {
          expect(answeredRow().querySelector('.c-memo')).toHaveTextContent('40평으로 다시 안내');
        },
        { timeout: MEMO_SAVE_WAIT_MS },
      );
      expect(memo).toHaveValue('40평으로 다시 안내');
      // 그 줄만 고친다. 목록을 다시 받지는 않는다.
      expect(historyRequests(app.server)).toHaveLength(1);
    });

    it('브랜드를 정하면 상세와 표의 그 줄이 바뀐다', async () => {
      const { app, user } = await missedOpen();
      app.server.on('PUT', '/v1/desk/calls/103/brand', () =>
        success({ ...MISSED_DETAIL, brandId: 2, brandName: '나브랜드', brandSource: 'MANUAL' }),
      );

      expect(missedRow().querySelector('.c-brand')).toHaveTextContent('미확인');

      await user.click(within(pane()).getByRole('button', { name: '브랜드 정하기' }));
      await user.click(await screen.findByRole('menuitem', { name: '나브랜드' }));

      expect(await screen.findByText('브랜드를 나브랜드로 정했어요')).toBeInTheDocument();
      expect(part('ident__hero')).toHaveTextContent('나브랜드지역 모름');
      expect(missedRow().querySelector('.c-brand')).toHaveTextContent('나브랜드');
    });

    it('받은 사람을 고치면 상세와 표의 그 줄이 바뀐다', async () => {
      const { app, user } = await answeredOpen();
      app.server.on('PUT', '/v1/desk/calls/101/answered-by', () =>
        success({
          ...ANSWERED_DETAIL,
          answeredByUserId: '00000000-0000-7000-8000-000000000003',
          answeredByName: '박상담',
          answeredBySource: 'MANUAL',
        }),
      );

      await user.click(within(pane()).getByRole('button', { name: '고치기' }));
      await user.click(await screen.findByRole('menuitemradio', { name: '박상담' }));

      expect(await screen.findByText('받은 사람을 박상담으로 고쳤어요')).toBeInTheDocument();
      expect(within(pane()).getByText('박상담')).toBeInTheDocument();
      expect(answeredRow().querySelector('.c-who')).toHaveTextContent('박상담');
      // 내가 받은 전화가 아니게 됐다.
      expect(answeredRow().querySelector('.is-me')).toBeNull();
    });
  });

  describe('닫히는 때와 남는 때', () => {
    it('거름을 바꿔 고른 통화가 목록에서 빠지면 닫힌다', async () => {
      const { app, user } = await answeredOpen();
      app.server.on('GET', '/v1/desk/calls', () => success(found([MISSED])));

      await user.click(screen.getByRole('button', { name: '내가 받은 전화' }));

      await waitFor(() => {
        expect(document.querySelector('.split')).not.toHaveAttribute('data-detail');
      });
      expect(within(list()).queryByRole('row', { name: /010-1234-5678/ })).toBeNull();
    });

    it('다른 화면에 갔다 와도 고른 통화의 상세가 열려 있다. 들어올 때 다시 받는다', async () => {
      const { app } = await answeredOpen();
      const asked = app.server.count('GET', DETAIL_101);

      await act(async () => app.router.navigate('/'));
      await act(async () => app.router.navigate('/history'));
      await screen.findByRole('table');

      expect(await within(pane()).findByText('010-1234-5678')).toBeInTheDocument();
      expect(answeredRow()).toHaveAttribute('aria-selected', 'true');
      await waitFor(() => {
        expect(app.server.count('GET', DETAIL_101)).toBe(asked + 1);
      });
    });
  });
});

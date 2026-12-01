import { success } from '@desk/api/testing';
import { formatWhen } from '@desk/ui';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MEMO_SAVE_DELAY_MS } from '../desk/memo-store';
import { found } from '../history/test-history';
import { currentUrl } from '../test-app';

import { HIDDEN_GROUP, KNOWN_CALL, KNOWN_GROUP, setUpSearchApp } from './test-search';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

// 저장은 입력을 쉰 뒤에 간다.
const MEMO_SAVE_WAIT_MS = MEMO_SAVE_DELAY_MS + 1_000;

const KNOWN = KNOWN_GROUP;
const CALL = KNOWN_CALL;
const MEMO_101 = '/v1/desk/calls/101/memo';
const NOW = new Date('2026-11-10T14:05:00+09:00');
const WHEN = formatWhen(new Date('2026-11-10T14:05:00+09:00'), NOW);
// 메모가 없는 부재중 한 통을 더한 묶음.
const WITH_MISSED = {
  ...KNOWN,
  matchedCount: 2,
  calls: [
    CALL,
    {
      ...CALL,
      callId: 102,
      status: 'MISSED',
      startedAt: '2026-11-07T09:30:00',
      connectedAt: null,
      inDurationSec: null,
      outDurationSec: null,
      answeredByUserId: null,
      answeredByName: null,
      answeredVia: null,
      inflowSourceId: null,
      inflowSourceName: null,
      memo: null,
    },
  ],
};

interface Rendered {
  readonly app: TestApp;
  readonly user: UserEvent;
}

// 번호 하나를 골라 오른쪽 칸을 연 화면. 넣지 않으면 견본의 010-1234-5678 묶음이다.
async function opened(group: unknown = KNOWN, path = '/search'): Promise<Rendered> {
  const app = setUpSearchApp({ path, answer: () => success(found([group])) });
  render(app.element);
  await app.start();
  const user = userEvent.setup();
  await user.click(await screen.findByRole('button', { name: /010-1234-5678|발신번호 표시 제한/ }));
  return { app, user };
}

function pane(): HTMLElement {
  return screen.getByRole('region', { name: '상세' });
}

function items(): HTMLElement[] {
  return within(pane()).getAllByRole('article');
}

function memoText(item: HTMLElement | undefined = items()[0]): HTMLElement {
  const text = item?.querySelector<HTMLElement>('.thread__memo-text');
  if (text === null || text === undefined) {
    throw new Error('메모의 글이 그려지지 않았다');
  }
  return text;
}

function memoField(): HTMLElement {
  return within(pane()).getByRole('textbox', { name: '메모' });
}

// 화면에서 끌어 고른 글자. 테스트 환경은 고른 글자를 돌려주지 않아서, 이것의 toString 을 바꿔 흉내 낸다.
function pageSelection(): Selection {
  const selection = window.getSelection();
  if (selection === null) {
    throw new Error('고른 글자를 읽을 수 없다');
  }
  return selection;
}

function saves(app: TestApp): unknown[] {
  return app.server.requests
    .filter((request) => request.method === 'PUT' && request.path === MEMO_101)
    .map((request) => request.body);
}

describe('검색 — 한 번호의 통화', () => {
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
    it('머리에 번호와 그 번호의 전체 통화 수, 번호 복사 · 닫기 단추가 있다', async () => {
      await opened();
      const head = pane().querySelector('.pane-head');

      expect(within(pane()).getByRole('heading', { name: '010-1234-5678' })).toBeInTheDocument();
      expect(head?.querySelector('.pane-head__meta')).toHaveTextContent('3건');
      expect(
        within(pane())
          .getAllByRole('button')
          .map((button) => button.getAttribute('aria-label'))
          .filter((label) => label === '번호 복사' || label === '닫기'),
      ).toStrictEqual(['번호 복사', '닫기']);
    });

    it('통화마다 언제 · 결과 · 받은 사람 · 통화 시간과 브랜드 · 지역 · 유입 경로, 메모를 보인다', async () => {
      await opened();
      const [item] = items();

      expect(item?.querySelector('.thread__top')?.textContent).toBe(`${WHEN}받음김상담3분 2초`);
      expect(item?.querySelector('.thread__where')?.textContent).toBe(
        '가브랜드 · 광주 북구 · 네이버',
      );
      expect(memoText(item)).toHaveTextContent('32평 견적 안내');
    });

    it('받지 못한 통화에는 받은 사람과 통화 시간이 없고, 메모가 없으면 "메모 없음"이다', async () => {
      await opened(WITH_MISSED);
      const [, missed] = items();

      expect(items()).toHaveLength(2);
      expect(missed?.querySelector('.thread__top')?.textContent).toBe(
        `${formatWhen(new Date('2026-11-07T09:30:00+09:00'), NOW)}부재중`,
      );
      expect(missed?.querySelector('.thread__where')?.textContent).toBe('가브랜드 · 광주 북구');
      expect(memoText(missed)).toHaveTextContent('메모 없음');
      expect(memoText(missed)).toHaveClass('thread__memo-text--none');
    });

    it('번호를 숨긴 묶음은 "발신번호 표시 제한"이고 번호 복사가 없다', async () => {
      await opened(HIDDEN_GROUP);

      expect(
        within(pane()).getByRole('heading', { name: '발신번호 표시 제한' }),
      ).toBeInTheDocument();
      expect(within(pane()).queryByRole('button', { name: '번호 복사' })).toBeNull();
      // 050 정보가 없는 통화라 브랜드 · 지역 줄이 없다.
      expect(items()[0]?.querySelector('.thread__where')).toBeNull();
    });

    it('찾은 글자를 메모에서 표시한다', async () => {
      await opened(KNOWN, `/search?q=${encodeURIComponent('견적')}`);

      expect(memoText().querySelector('mark')).toHaveTextContent('견적');
    });

    it('서버가 그 번호의 통화를 다 주지 않았으면 몇 건까지 보이는지 적는다', async () => {
      await opened({ ...WITH_MISSED, matchedCount: 73, totalCallCount: 80 });

      expect(pane().querySelector('.thread__more')?.textContent).toBe('최근 2건까지 보임');
    });

    it('다 보이면 그 줄이 없다', async () => {
      await opened(WITH_MISSED);

      expect(pane().querySelector('.thread__more')).toBeNull();
    });
  });

  describe('머리 줄과 통화의 단추', () => {
    it('번호 복사를 누르면 번호를 복사하고 알린다', async () => {
      const { user } = await opened();

      await user.click(within(pane()).getByRole('button', { name: '번호 복사' }));

      await expect(navigator.clipboard.readText()).resolves.toBe('01012345678');
      expect(await screen.findByText('번호를 복사했어요')).toBeInTheDocument();
    });

    it('통화의 "상담 화면에서 열기"를 누르면 그 통화를 상담 화면의 탭으로 연다', async () => {
      const { app, user } = await opened(WITH_MISSED);

      await user.click(
        within(items()[1] ?? pane()).getByRole('button', { name: '상담 화면에서 열기' }),
      );

      expect(currentUrl(app.router)).toBe('/');
      expect(app.desk.tabs.getState().activeId).toBe(102);
    });

    it('닫기 단추나 Esc 로 닫는다. 고른 줄 표시도 지워진다', async () => {
      const { user } = await opened();
      const row = (): HTMLElement =>
        within(screen.getByRole('region', { name: '고객 번호별 결과' })).getByRole('button', {
          name: /010-1234-5678/,
        });

      await user.click(within(pane()).getByRole('button', { name: '닫기' }));

      expect(document.querySelector('.split')).not.toHaveAttribute('data-detail');
      expect(row()).not.toHaveAttribute('aria-current');

      await user.click(row());
      await user.keyboard('{Escape}');

      expect(document.querySelector('.split')).not.toHaveAttribute('data-detail');
    });
  });

  describe('메모 고치기', () => {
    it('메모를 누르면 그 자리에서 고치는 칸이 열리고 글 끝에 커서가 온다', async () => {
      const { user } = await opened();

      await user.click(memoText());

      expect(memoField()).toHaveValue('32평 견적 안내');
      expect(memoField()).toHaveFocus();
      expect(memoField()).toHaveProperty('selectionStart', '32평 견적 안내'.length);
      expect(items()[0]?.querySelector('.thread__memo-text')).toBeNull();
    });

    it('쓰면 저장하고, 칸에서 나오면 고친 글이 보인다. 왼쪽 목록의 메모 줄도 바뀐다', async () => {
      const { app, user } = await opened();
      app.server.on('PUT', MEMO_101, () =>
        success({
          content: '32평 견적 안내, 토요일 방문',
          updatedByUserId: '00000000-0000-7000-8000-000000000002',
          updatedByName: '김상담',
          updatedAt: '2026-11-10T14:06:00',
        }),
      );
      await user.click(memoText());

      await user.type(memoField(), ', 토요일 방문');

      expect(
        await within(pane()).findByText(/^저장됨/, {}, { timeout: MEMO_SAVE_WAIT_MS }),
      ).toBeInTheDocument();
      expect(saves(app)).toStrictEqual([{ content: '32평 견적 안내, 토요일 방문' }]);

      await user.click(within(pane()).getByRole('heading', { name: '010-1234-5678' }));

      expect(within(pane()).queryByRole('textbox')).toBeNull();
      expect(memoText()).toHaveTextContent('32평 견적 안내, 토요일 방문');
      expect(document.querySelector('.group-row__memo')).toHaveTextContent(
        '32평 견적 안내, 토요일 방문',
      );
    });

    it('저장이 끝나기 전에 칸에서 나와도 고친 글이 바로 보이고, 저장은 이어서 한다', async () => {
      const { app, user } = await opened();
      app.server.on('PUT', MEMO_101, () =>
        success({
          content: '예약 확정',
          updatedByUserId: '00000000-0000-7000-8000-000000000002',
          updatedByName: '김상담',
          updatedAt: '2026-11-10T14:06:00',
        }),
      );
      await user.click(memoText());
      await user.clear(memoField());
      await user.type(memoField(), '예약 확정');

      fireEvent.blur(memoField());

      expect(memoText()).toHaveTextContent('예약 확정');
      await waitFor(() => {
        expect(saves(app)).toStrictEqual([{ content: '예약 확정' }]);
      });
      expect(memoText()).toHaveTextContent('예약 확정');
    });

    it('다 지우고 나오면 "메모 없음"으로 돌아간다', async () => {
      const { app, user } = await opened();
      app.server.on('PUT', MEMO_101, () => success());
      await user.click(memoText());

      await user.clear(memoField());
      fireEvent.blur(memoField());

      expect(memoText()).toHaveTextContent('메모 없음');
      // 빈 글이 아니라 메모가 없는 것으로 적는다(서버가 주는 모양과 같게).
      expect(app.search.getState().groups[0]?.calls[0]?.memo).toBeNull();
      await waitFor(() => {
        expect(saves(app)).toStrictEqual([{ content: '' }]);
      });
    });

    it('고치는 칸에서 Esc 를 누르면 고치기만 끝난다. 오른쪽 칸은 닫히지 않는다', async () => {
      const { user } = await opened();
      await user.click(memoText());

      await user.keyboard('{Escape}');

      expect(within(pane()).queryByRole('textbox')).toBeNull();
      expect(document.querySelector('.split')).toHaveAttribute('data-detail', 'open');
      expect(memoText()).toHaveTextContent('32평 견적 안내');
    });

    it('키보드로도 고치기 시작한다: 메모에 초점을 두고 Enter', async () => {
      const { user } = await opened();
      memoText().focus();

      await user.keyboard('{Enter}');

      expect(memoField()).toHaveFocus();
    });

    it('메모의 글자를 끌어 고르는 중이면 고치기로 넘어가지 않는다', async () => {
      await opened();
      const picked = vi.spyOn(pageSelection(), 'toString').mockReturnValue('견적');

      fireEvent.click(memoText());

      expect(within(pane()).queryByRole('textbox')).toBeNull();

      picked.mockRestore();
      fireEvent.click(memoText());

      expect(memoField()).toBeInTheDocument();
    });

    it('메모가 없는 통화도 눌러서 쓴다', async () => {
      const { app, user } = await opened(WITH_MISSED);
      app.server.on('PUT', '/v1/desk/calls/102/memo', () =>
        success({
          content: '다시 전화드리기로 함',
          updatedByUserId: '00000000-0000-7000-8000-000000000002',
          updatedByName: '김상담',
          updatedAt: '2026-11-10T14:06:00',
        }),
      );

      await user.click(memoText(items()[1]));
      await user.type(memoField(), '다시 전화드리기로 함');
      fireEvent.blur(memoField());

      expect(memoText(items()[1])).toHaveTextContent('다시 전화드리기로 함');
      expect(memoText(items()[1])).not.toHaveClass('thread__memo-text--none');
    });
  });
});

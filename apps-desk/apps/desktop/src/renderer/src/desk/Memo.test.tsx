import { failure, serverMessages, serverResponses, success } from '@desk/api/testing';
import { formatTime } from '@desk/ui';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';
import { QUICK_TAGS } from '../test-app';

import { MEMO_SAVE_DELAY_MS } from './memo-store';
import { bodyField, callView, DETAIL_101, receive, settle, setUpCallDesk } from './test-call-view';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

// 저장은 입력을 쉰 뒤에 간다.
const MEMO_SAVE_WAIT_MS = MEMO_SAVE_DELAY_MS + 1_000;

const MEMO_101 = '/v1/desk/calls/101/memo';
const EXISTING = '32평 견적 안내';
// 견본의 메모가 저장된 시각(서버 시각 14:05)과, 아래 서버가 저장했다고 답하는 시각(14:06).
// 화면에는 PC 의 시간대로 보인다.
const SAVED_BEFORE = formatTime(new Date('2026-11-10T14:05:07+09:00'));
const SAVED_NOW = formatTime(new Date('2026-11-10T14:06:00+09:00'));

interface RenderedDesk {
  readonly app: TestApp;
  readonly user: UserEvent;
}

async function renderDesk(): Promise<RenderedDesk> {
  const app = setUpCallDesk();
  render(app.element);
  await app.start();
  return { app, user: userEvent.setup() };
}

function memoBox(): HTMLTextAreaElement {
  return within(callView()).getByRole<HTMLTextAreaElement>('textbox', { name: '메모' });
}

function memoState(): Element | null {
  return callView().querySelector('.section__meta');
}

// 메모 저장을 받아 주는 서버. 김상담이 14:06 에 쓴 것으로 답한다.
function acceptMemo(app: TestApp): void {
  app.server.on('PUT', MEMO_101, (request) =>
    success({
      content: bodyField(request.body, 'content'),
      updatedByUserId: '00000000-0000-7000-8000-000000000002',
      updatedByName: '김상담',
      updatedAt: '2026-11-10T14:06:00',
    }),
  );
}

function saved(app: TestApp): unknown[] {
  return app.server.requests
    .filter((request) => request.method === 'PUT' && request.path === MEMO_101)
    .map((request) => bodyField(request.body, 'content'));
}

// 지난 통화 101(김상담이 쓴 메모가 있다)을 탭으로 연 화면.
async function openPastCall(): Promise<RenderedDesk> {
  const desk = await renderDesk();
  acceptMemo(desk.app);
  await desk.user.click(screen.getByRole('button', { name: /010-1234-5678/ }));
  await settle();
  return desk;
}

describe('메모', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  describe('보이기', () => {
    it('지난 통화를 열면 적어 둔 메모와 저장된 때를 보인다. 내가 쓴 것이면 이름은 적지 않는다', async () => {
      await openPastCall();

      expect(memoBox()).toHaveValue(EXISTING);
      expect(memoState()).toHaveAttribute('data-state', 'saved');
      expect(memoState()?.textContent).toBe(`저장됨 ${SAVED_BEFORE}`);
    });

    it('다른 상담사가 쓴 메모에는 그 사람 이름을 붙인다', async () => {
      const { app, user } = await renderDesk();
      const { data } = serverResponses.callDetail;
      app.server.on('GET', DETAIL_101, () =>
        success({
          ...data,
          memo: {
            ...data.memo,
            updatedByUserId: '00000000-0000-7000-8000-000000000003',
            updatedByName: '박상담',
          },
        }),
      );

      await user.click(screen.getByRole('button', { name: /010-1234-5678/ }));
      await settle();

      expect(memoState()?.textContent).toBe(`저장됨 ${SAVED_BEFORE} · 박상담`);
    });

    it('울림 카드에는 메모가 실려 오지 않아서, 서버에 있던 메모를 받아 와 보인다', async () => {
      const { app } = await renderDesk();

      await receive(app, MY_CALLS, serverMessages.callRing);

      expect(memoBox()).toHaveValue(EXISTING);
    });

    it('메모가 없는 통화는 빈 칸이고 저장 상태도 비어 있다', async () => {
      const { app } = await renderDesk();

      await receive(app, MY_CALLS, serverMessages.callRingBare);

      expect(memoBox()).toHaveValue('');
      expect(memoState()).toBeEmptyDOMElement();
    });
  });

  describe('쓰기', () => {
    it('쓰면 "저장 중"이었다가, 쉬면 저장되고 "저장됨"과 시각을 보인다. 저장 단추는 없다', async () => {
      const { app, user } = await openPastCall();

      await user.type(memoBox(), ', 24일 오전 희망');

      expect(memoState()).toHaveTextContent(/^저장 중$/);
      expect(memoState()).not.toHaveAttribute('data-state');

      await waitFor(
        () => {
          expect(memoState()?.textContent).toBe(`저장됨 ${SAVED_NOW}`);
        },
        { timeout: MEMO_SAVE_WAIT_MS },
      );

      expect(saved(app)).toStrictEqual([`${EXISTING}, 24일 오전 희망`]);
      expect(within(callView()).queryByRole('button', { name: /저장/ })).toBeNull();
    });

    it('저장하지 못하면 빨갛게 알린다. 쓴 글은 그대로 남는다', async () => {
      const { app, user } = await openPastCall();
      app.server.on('PUT', MEMO_101, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      await user.type(memoBox(), '!');

      expect(
        await within(callView()).findByRole('alert', {}, { timeout: MEMO_SAVE_WAIT_MS }),
      ).toHaveTextContent('저장하지 못했어요');
      expect(memoState()).toHaveAttribute('data-state', 'failed');
      expect(memoBox()).toHaveValue(`${EXISTING}!`);
    });

    it('다른 탭을 보다 와도 쓰던 글이 남아 있다', async () => {
      const { app, user } = await openPastCall();
      await user.type(memoBox(), '!');
      await receive(app, MY_CALLS, serverMessages.callRingBare);

      expect(memoBox()).toHaveValue('');

      act(() => {
        app.desk.tabs.select(101);
      });

      expect(memoBox()).toHaveValue(`${EXISTING}!`);
    });

    it('서버가 받는 길이까지만 쓸 수 있다', async () => {
      await openPastCall();

      expect(memoBox()).toHaveAttribute('maxlength', '2000');
    });
  });

  describe('빠른 태그', () => {
    it('관리자가 정한 태그가 그 순서대로 놓인다', async () => {
      await openPastCall();
      const tags = within(screen.getByRole('group', { name: '빠른 태그' })).getAllByRole('button');

      expect(tags.map((tag) => tag.textContent)).toStrictEqual([
        '견적만 문의',
        '예약 확정',
        '날짜 조율 필요',
        '할인 요청',
        '문자로 견적서 요청',
        '다시 연락주기로 함',
      ]);
    });

    it('누르면 커서 자리에 "[태그] "로 들어가고 저장된다. 앞 글과 붙지 않게 한 칸 띈다', async () => {
      const { app, user } = await openPastCall();
      memoBox().setSelectionRange(EXISTING.length, EXISTING.length);

      await user.click(screen.getByRole('button', { name: '예약 확정' }));

      expect(memoBox()).toHaveValue(`${EXISTING} [예약 확정] `);
      expect(memoBox()).toHaveFocus();
      expect(memoBox().selectionStart).toBe(`${EXISTING} [예약 확정] `.length);
      await waitFor(
        () => {
          expect(saved(app)).toStrictEqual([`${EXISTING} [예약 확정] `]);
        },
        { timeout: MEMO_SAVE_WAIT_MS },
      );
    });

    it('글 맨 앞에 넣을 때는 띄지 않는다. 고른 글이 있으면 그 자리를 바꾼다', async () => {
      const { user } = await openPastCall();
      memoBox().setSelectionRange(0, 0);

      await user.click(screen.getByRole('button', { name: '할인 요청' }));

      expect(memoBox()).toHaveValue(`[할인 요청] ${EXISTING}`);

      memoBox().setSelectionRange('[할인 요청] '.length, memoBox().value.length);
      await user.click(screen.getByRole('button', { name: '견적만 문의' }));

      expect(memoBox()).toHaveValue('[할인 요청] [견적만 문의] ');
    });

    it('Alt+숫자로도 넣는다. 초점이 어디에 있든 듣고, 다른 글쇠와 함께 누른 것은 넘긴다', async () => {
      const { app } = await renderDesk();
      await receive(app, MY_CALLS, serverMessages.callRingBare);

      fireEvent.keyDown(document.body, { code: 'Digit2', altKey: true });

      expect(memoBox()).toHaveValue('[예약 확정] ');

      fireEvent.keyDown(document.body, { code: 'Digit6', altKey: true });
      fireEvent.keyDown(document.body, { code: 'Digit1', altKey: true, ctrlKey: true });
      fireEvent.keyDown(document.body, { code: 'Digit7', altKey: true });
      fireEvent.keyDown(document.body, { code: 'Digit3' });

      expect(memoBox()).toHaveValue('[예약 확정] [다시 연락주기로 함] ');
    });

    it('일곱째부터는 단축키가 없다. 눌러서는 넣는다', async () => {
      const app = setUpCallDesk();
      app.server.on('GET', '/v1/desk/quick-tags', () =>
        success([...QUICK_TAGS, { id: 7, name: '재방문' }]),
      );
      render(app.element);
      await app.start();
      await receive(app, MY_CALLS, serverMessages.callRingBare);
      const user = userEvent.setup();

      fireEvent.keyDown(document.body, { code: 'Digit7', altKey: true });

      expect(memoBox()).toHaveValue('');

      await user.click(screen.getByRole('button', { name: '재방문' }));

      expect(memoBox()).toHaveValue('[재방문] ');
    });

    it('관리자가 태그를 다 지웠으면 태그 줄이 없다. 메모는 그대로 쓴다', async () => {
      const app = setUpCallDesk();
      app.server.on('GET', '/v1/desk/quick-tags', () => success([]));
      render(app.element);
      await app.start();
      await receive(app, MY_CALLS, serverMessages.callRingBare);

      expect(screen.queryByRole('group', { name: '빠른 태그' })).not.toBeInTheDocument();
      expect(memoBox()).toBeInTheDocument();

      fireEvent.keyDown(document.body, { code: 'Digit1', altKey: true });

      expect(memoBox()).toHaveValue('');
    });
  });
});

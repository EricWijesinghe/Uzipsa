import { serverMessages } from '@desk/api/testing';
import { formatWhen } from '@desk/ui';
import { render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { beforeEach, describe, expect, it } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { callView, receive, setUpCallDesk } from './test-call-view';

import type { TestApp } from '../test-app';
import type { UserEvent } from '@testing-library/user-event';

const [PREVIOUS] = serverMessages.callRing.payload.history.recent;
// 견본의 지난 통화가 온 때(서버 시각 11월 7일 14:05)를 사흘 뒤에 본 모양. 화면에는 PC 의 시간대로 보인다.
const WHEN = formatWhen(
  new Date('2026-11-07T14:05:00+09:00'),
  new Date('2026-11-10T14:05:00+09:00'),
);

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

// 101 이 울리는 화면. 같은 번호의 지난 통화는 넘겨준 것으로 한다.
async function ringing(history: unknown): Promise<RenderedDesk> {
  const desk = await renderDesk();
  await receive(desk.app, MY_CALLS, {
    ...serverMessages.callRing,
    payload: { ...serverMessages.callRing.payload, history },
  });
  return desk;
}

function side(): HTMLElement {
  const column = callView().querySelector<HTMLElement>('.callview__side');
  if (column === null) {
    throw new Error('오른쪽 칸이 그려지지 않았다');
  }
  return column;
}

describe('지난 상담', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  it('같은 번호의 지난 통화를 건수와 함께 보인다. 언제 · 결과 · 받은 사람 · 어디서 왔는지와 메모 본문을 적는다', async () => {
    await ringing({ previousCallCount: 1, recent: [PREVIOUS] });

    expect(within(side()).getByRole('heading', { name: '지난 상담' })).toBeInTheDocument();
    expect(side().querySelector('.pane-head__meta')).toHaveTextContent('1건');
    const [item] = within(side()).getAllByRole('article');

    expect(item?.querySelector('.history__top')?.textContent).toBe(`${WHEN}받음김상담`);
    expect(item?.querySelector('.history__where')).toHaveTextContent(
      '가브랜드 · 광주 북구 · 네이버',
    );
    expect(item?.querySelector('.history__memo')).toHaveTextContent('32평 견적 안내');
  });

  it('"모두 보기"는 이 번호로 검색 화면에 간다', async () => {
    await ringing({ previousCallCount: 7, recent: [PREVIOUS] });

    expect(side().querySelector('.pane-head__meta')).toHaveTextContent('7건');
    expect(within(side()).getByRole('link', { name: '모두 보기' })).toHaveAttribute(
      'href',
      '/search?callerNumber=01012345678',
    );
  });

  it('처음 온 번호는 "없음"이라고 적는다', async () => {
    await ringing({ previousCallCount: 0, recent: [] });

    expect(side()).toHaveTextContent(/^지난 상담없음$/);
  });

  it('번호를 숨긴 전화는 지난 통화를 알 수 없어서 "번호 표시 제한"이라고 적는다', async () => {
    const { app } = await renderDesk();

    await receive(app, MY_CALLS, serverMessages.callRingBare);

    expect(side()).toHaveTextContent(/^지난 상담번호 표시 제한$/);
  });

  it('메모가 없는 통화는 "메모 없음", 어디서 왔는지 모르는 통화는 그 줄을 뺀다', async () => {
    await ringing({
      previousCallCount: 1,
      recent: [
        {
          ...PREVIOUS,
          status: 'MISSED',
          answeredByName: null,
          brandName: null,
          regionName: null,
          district: null,
          inflowSourceName: null,
          memo: null,
        },
      ],
    });
    const [item] = within(side()).getAllByRole('article');

    expect(item?.querySelector('.history__top')?.textContent).toBe(`${WHEN}부재중`);
    expect(item?.querySelector('.history__where')).toBeNull();
    expect(item).toHaveTextContent(/메모 없음$/);
  });

  it('긴 메모는 접어 두고 "더 보기"로 편다. 짧은 메모에는 단추가 없다', async () => {
    const long = '입주 청소 문의. '.repeat(14);
    const { user } = await ringing({
      previousCallCount: 2,
      recent: [
        { ...PREVIOUS, callId: 91, memo: long },
        { ...PREVIOUS, callId: 90 },
      ],
    });
    const memos = side().querySelectorAll('.history__memo');

    expect(memos[0]).toHaveClass('history__memo--clamp');
    expect(memos[1]).not.toHaveClass('history__memo--clamp');
    expect(within(side()).getAllByRole('button', { name: '더 보기' })).toHaveLength(1);

    await user.click(within(side()).getByRole('button', { name: '더 보기' }));

    expect(memos[0]).not.toHaveClass('history__memo--clamp');
    expect(memos[0]).toHaveTextContent(long.trim());
    expect(within(side()).queryByRole('button', { name: '더 보기' })).toBeNull();
  });

  it('지난 통화의 탭에는 지난 상담 대신 통화 정보가 온다', async () => {
    const { user } = await renderDesk();

    await user.click(screen.getByRole('button', { name: /010-1234-5678/ }));

    expect(await within(side()).findByRole('heading', { name: '통화 정보' })).toBeInTheDocument();
    expect(within(side()).queryByRole('heading', { name: '지난 상담' })).toBeNull();
  });
});

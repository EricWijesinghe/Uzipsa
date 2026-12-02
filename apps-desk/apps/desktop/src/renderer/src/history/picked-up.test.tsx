import { json, serverResponses, success } from '@desk/api/testing';
import { render, screen, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { TWO_CALLS } from '../desk/test-desk';
import { KNOWN_CALL, KNOWN_GROUP, setUpSearchApp } from '../search/test-search';

import { DETAIL_101, found, setUpHistoryApp } from './test-history';

import type { TestApp } from '../test-app';

// 견본의 101 을 김상담(나)이 당겨받은 것으로 바꾼 한 줄.
const [ANSWERED] = TWO_CALLS;
const PICKED_UP_ROW = { ...ANSWERED, pickedUp: true };
// 견본의 당겨받은 통화 상세: 자리 1 에서 울리던 것을 자리 2 의 김상담이 14:05:08 에 받았다.
const PICKED_UP_DETAIL = serverResponses.callDetailPickedUp;

// 화면에 보이는 시각. 테스트를 돌리는 곳의 시간대로 적는다.
function clockText(serverTime: string): string {
  const date = new Date(`${serverTime}+09:00`);
  return [date.getHours(), date.getMinutes(), date.getSeconds()]
    .map((part) => String(part).padStart(2, '0'))
    .join(':');
}

async function renderHistory(): Promise<TestApp> {
  const app = setUpHistoryApp({ answer: () => success(found([PICKED_UP_ROW])) });
  app.server.on('GET', DETAIL_101, () => json(200, PICKED_UP_DETAIL));
  render(app.element);
  await app.start();
  await screen.findByRole('table');
  return app;
}

function row(): HTMLElement {
  return within(screen.getByRole('region', { name: '통화 목록' })).getByRole('row', {
    name: /010-1234-5678/,
  });
}

function pane(): HTMLElement {
  return screen.getByRole('region', { name: '상세' });
}

describe('기록의 당겨받음', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
    // PC 의 날짜를 서버(견본)와 같은 날로 맞춘다. 타이머는 진짜로 둔다.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-10T14:05:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('수신 기록의 받은 사람 옆에 당겨받음을 적는다', async () => {
    await renderHistory();

    expect(row()).toHaveTextContent('김상담 당겨받음');
  });

  it('통화 상세의 받은 사람에 당겨받음을 붙이고, 무엇으로 알았는지를 "키폰 연결"이라고 적는다', async () => {
    const user = userEvent.setup();
    await renderHistory();

    await user.click(row());
    await within(pane()).findByText('울린 순서');

    const info = pane().querySelector('.dl');
    expect(info).toHaveTextContent('받은 사람김상담당겨받음');
    expect(info).toHaveTextContent('확인키폰 연결');
  });

  it('울린 순서의 끝에 받은 자리를 따로 적는다. 그 자리는 울린 적이 없다', async () => {
    const user = userEvent.setup();
    await renderHistory();

    await user.click(row());
    await within(pane()).findByText('울린 순서');

    const items = [...pane().querySelectorAll('.timeline__item')];
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent('자리 1');
    expect(items[0]).toHaveAttribute('data-answered', 'false');
    expect(items[1]).toHaveTextContent(
      `자리 2 · 김상담당겨받음${clockText('2026-11-10T14:05:08')}`,
    );
    expect(items[1]).toHaveAttribute('data-answered', 'true');
  });

  it('검색에서 고른 번호의 통화에도 당겨받음을 적는다', async () => {
    const user = userEvent.setup();
    const group = { ...KNOWN_GROUP, calls: [{ ...KNOWN_CALL, pickedUp: true }] };
    const app = setUpSearchApp({ answer: () => success(found([group])) });
    render(app.element);
    await app.start();

    await user.click(await screen.findByRole('button', { name: /010-1234-5678/ }));

    expect(within(pane()).getAllByRole('article')[0]).toHaveTextContent('김상담 · 당겨받음');
  });
});

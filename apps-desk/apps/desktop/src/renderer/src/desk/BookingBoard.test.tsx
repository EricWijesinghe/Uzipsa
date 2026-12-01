import { failure, json, serverResponses, success } from '@desk/api/testing';
import { act, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { setUpDeskApp } from './test-desk';
import { BOARD_REFRESH_MS } from './use-booking-board';

import type { TestApp } from '../test-app';

const BOOKINGS = '/v1/desk/booking-board';
// 견본: 로그인한 김상담(2)이 오늘 1 · 이번 달 3, 이상담은 예약이 없다.
const BOARD = serverResponses.bookingBoard.data;

async function renderDesk(prepare: (app: TestApp) => void): Promise<TestApp> {
  const app = setUpDeskApp();
  prepare(app);
  render(app.element);
  await app.start();
  return app;
}

// 표의 줄마다 칸의 글자(머리 줄 포함).
function boardRows(): string[][] {
  return within(screen.getByRole('table', { name: '예약' }))
    .getAllByRole('row')
    .map((row) => [...row.querySelectorAll('th, td')].map((cell) => cell.textContent));
}

// 받던 것이 화면에 닿을 때까지 기다린다. 가짜 시계는 주기만 잡으므로 이 기다림은 진짜로 흐른다.
async function settle(): Promise<void> {
  await act(async () => {
    await new Promise<void>((resolve) => {
      setTimeout(resolve, 0);
    });
  });
}

function asked(app: TestApp): number {
  return app.server.requests.filter((request) => request.path === BOOKINGS).length;
}

describe('대기 화면의 예약 수', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('상담사마다 오늘과 이번 달의 예약을 서버가 준 순서대로 적고, 내 줄에 "나"를 붙인다', async () => {
    await renderDesk((app) => {
      app.server.on('GET', BOOKINGS, () =>
        success({
          ...BOARD,
          agents: [
            {
              userId: '00000000-0000-7000-8000-000000000003',
              userName: '이상담',
              today: 2,
              month: 14,
            },
            {
              userId: '00000000-0000-7000-8000-000000000002',
              userName: '김상담',
              today: 1,
              month: 11,
            },
            {
              userId: '00000000-0000-7000-8000-000000000004',
              userName: '박상담',
              today: 0,
              month: 0,
            },
          ],
        }),
      );
    });

    expect(boardRows()).toStrictEqual([
      ['상담사', '오늘', '이번 달'],
      ['1이상담', '2', '14'],
      ['2김상담나', '1', '11'],
      ['3박상담', '0', '0'],
    ]);
    expect(screen.getByRole('rowheader', { name: /김상담/ }).closest('tr')).toHaveClass(
      'board__me',
    );
    expect(screen.getByRole('rowheader', { name: /이상담/ }).closest('tr')).not.toHaveClass(
      'board__me',
    );
  });

  it('아직 예약을 셀 수 없으면 표가 없다', async () => {
    await renderDesk((app) => {
      app.server.on('GET', BOOKINGS, () => json(200, serverResponses.bookingBoardNotYet));
    });

    expect(screen.getByText('대기 중')).toBeInTheDocument();
    expect(screen.queryByRole('table', { name: '예약' })).not.toBeInTheDocument();
  });

  it('받지 못하면 표 없이 대기 화면만 보인다', async () => {
    const app = await renderDesk((each) => {
      each.server.on('GET', BOOKINGS, () => failure(500, 'INTERNAL_SERVER_ERROR'));
    });

    expect(asked(app)).toBe(1);
    expect(screen.getByText('대기 중')).toBeInTheDocument();
    expect(screen.queryByRole('table', { name: '예약' })).not.toBeInTheDocument();
  });

  it('대기 화면이 보이는 동안 1분마다 다시 받는다. 다시 받다 실패해도 앞서 받은 것을 지우지 않는다', async () => {
    let month = 3;
    let broken = false;
    const app = await renderDesk((each) => {
      each.server.on('GET', BOOKINGS, () =>
        broken
          ? failure(500, 'INTERNAL_SERVER_ERROR')
          : success({
              ...BOARD,
              agents: [
                {
                  userId: '00000000-0000-7000-8000-000000000002',
                  userName: '김상담',
                  today: 1,
                  month,
                },
              ],
            }),
      );
    });
    expect(boardRows()[1]).toStrictEqual(['1김상담나', '1', '3']);

    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
    // 가짜 시계는 이미 걸린 주기를 모른다. 다른 화면에 다녀와 대기 화면을 새로 그리면 새 시계로 주기가 걸린다.
    await act(async () => {
      await app.router.navigate('/history');
    });
    await act(async () => {
      await app.router.navigate('/');
    });
    await settle();
    const before = asked(app);

    month = 4;
    act(() => {
      vi.advanceTimersByTime(BOARD_REFRESH_MS);
    });
    await settle();

    expect(asked(app)).toBe(before + 1);
    expect(boardRows()[1]).toStrictEqual(['1김상담나', '1', '4']);

    broken = true;
    act(() => {
      vi.advanceTimersByTime(BOARD_REFRESH_MS);
    });
    await settle();

    expect(asked(app)).toBe(before + 2);
    expect(boardRows()[1]).toStrictEqual(['1김상담나', '1', '4']);
  });
});

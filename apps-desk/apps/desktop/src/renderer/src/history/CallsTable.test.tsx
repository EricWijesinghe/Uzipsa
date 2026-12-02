import { failure, success } from '@desk/api/testing';
import { formatTime } from '@desk/ui';
import { render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { TWO_CALLS } from '../desk/test-desk';

import { found, historyRequests, holdAnswers, setUpHistoryApp } from './test-history';

import type { TestApp } from '../test-app';
import type { HistoryAppOptions } from './test-history';

const [ANSWERED] = TWO_CALLS;
// 견본의 두 통이 들어온 시각(서버 시각 14:05). 화면에는 PC 의 시간대로 보인다.
const AT = formatTime(new Date('2026-11-10T14:05:00+09:00'));

async function renderHistory(options: HistoryAppOptions = {}): Promise<TestApp> {
  const app = setUpHistoryApp(options);
  render(app.element);
  await app.start();
  return app;
}

async function renderCalls(calls: readonly unknown[], path?: string): Promise<TestApp> {
  const app = await renderHistory({ path, answer: () => success(found(calls)) });
  await screen.findByRole('table');
  return app;
}

function list(): HTMLElement {
  return screen.getByRole('region', { name: '통화 목록' });
}

function texts(elements: Iterable<Element>): string[] {
  return [...elements].map((element) => element.textContent);
}

// 통화 줄마다의 칸 글자.
function rows(): string[][] {
  return [...list().querySelectorAll('tbody tr:not(.day-row)')].map((row) =>
    texts(row.querySelectorAll('td')),
  );
}

function column(className: string): string[] {
  return texts(list().querySelectorAll(`tbody .${className}`));
}

function scroller(): HTMLElement {
  const element = list().querySelector<HTMLElement>('.list-scroll');
  if (element === null) {
    throw new Error('목록이 그려지지 않았다');
  }
  return element;
}

function pager(): HTMLElement | null {
  return list().querySelector<HTMLElement>('.pager');
}

describe('수신 기록 — 통화 표', () => {
  beforeEach(() => {
    window.innerWidth = 1440;
    // PC 의 날짜를 서버(견본)와 같은 날로 맞춘다. 타이머는 진짜로 둔다.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-10T14:05:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('통화마다 시각 · 상태 · 번호 · 지역 · 브랜드 · 유입 경로 · 받은 사람 · 통화 시간 · 메모를 보인다', async () => {
    await renderCalls(TWO_CALLS);

    expect(texts(within(list()).getAllByRole('columnheader'))).toStrictEqual([
      '시각',
      '상태',
      '고객 번호',
      '지역',
      '브랜드',
      '유입 경로',
      '받은 사람',
      '통화',
      '메모',
    ]);
    expect(rows()).toStrictEqual([
      [
        AT,
        '받음',
        '010-1234-5678',
        '광주북구',
        '가브랜드',
        '네이버',
        '김상담',
        '3분 2초',
        '32평 견적 안내',
      ],
      [AT, '부재중', '표시 제한', '-', '미확인', '-', '-', '-', ''],
    ]);
    expect(pager()).toHaveTextContent('1–2 / 2건');
  });

  it('부재중 줄과 내가 받은 전화를 눈에 띄게 한다', async () => {
    await renderCalls([
      ...TWO_CALLS,
      {
        ...ANSWERED,
        callId: 201,
        answeredByUserId: '00000000-0000-7000-8000-000000000003',
        answeredByName: '박상담',
      },
    ]);
    const [mine, missed, others] = list().querySelectorAll('tbody tr');

    expect(mine?.querySelector('.is-me')).toHaveTextContent('김상담');
    expect(missed).toHaveAttribute('data-tone', 'miss');
    expect(others?.querySelector('.is-me')).toBeNull();
    expect(others).not.toHaveAttribute('data-tone');
  });

  it('휴대폰으로 받은 전화에는 "휴대폰"이 붙는다. 누가 받았는지 모르면 "휴대폰"만 적는다', async () => {
    await renderCalls([
      { ...ANSWERED, callId: 201, answeredVia: 'MOBILE' },
      {
        ...ANSWERED,
        callId: 202,
        answeredVia: 'MOBILE',
        answeredByUserId: null,
        answeredByName: null,
      },
    ]);

    expect(column('c-who')).toStrictEqual(['김상담 휴대폰', '휴대폰']);
  });

  it('통화 시간은 업체가 준 두 값 가운데 있는 쪽을 쓴다', async () => {
    await renderCalls([
      { ...ANSWERED, callId: 201, outDurationSec: null, inDurationSec: 45 },
      { ...ANSWERED, callId: 202, outDurationSec: 0, inDurationSec: 0 },
    ]);

    expect(column('c-dur')).toStrictEqual(['45초', '-']);
  });

  it('메모는 첫 줄만 보이고, 마우스를 올리면 전부 보인다', async () => {
    await renderCalls([{ ...ANSWERED, memo: '32평 견적 안내\n다음 주 화요일 희망' }]);
    const memo = list().querySelector('tbody .c-memo');

    expect(memo).toHaveTextContent(/^32평 견적 안내$/);
    expect(memo).toHaveAttribute('title', '32평 견적 안내\n다음 주 화요일 희망');
  });

  describe('날짜 묶음', () => {
    const THREE_DAYS = [
      { ...ANSWERED, callId: 301, startedAt: '2026-11-10T14:05:00' },
      // 세계 표준시로는 아직 9일이다. 묶는 날짜는 서버 달력을 따른다.
      { ...ANSWERED, callId: 302, startedAt: '2026-11-10T00:30:00' },
      { ...ANSWERED, callId: 303, startedAt: '2026-11-09T23:30:00' },
    ];

    it('하루를 볼 때는 날짜 줄이 없다', async () => {
      await renderCalls(THREE_DAYS);

      expect(list().querySelector('.day-row')).toBeNull();
    });

    it('기간을 볼 때는 날짜가 바뀌는 자리에 날짜와 요일을 적은 줄이 들어간다', async () => {
      await renderCalls(THREE_DAYS, '/history?from=2026-11-08&to=2026-11-10');

      expect(
        [...list().querySelectorAll('tbody tr')].map((row) =>
          row.classList.contains('day-row') ? row.textContent : 'call',
        ),
      ).toStrictEqual(['11월 10일 (화) · 오늘', 'call', 'call', '11월 9일 (월)', 'call']);
    });
  });

  describe('쪽 넘기기', () => {
    it('몇 번째부터 몇 번째까지인지와 전체 건수를 보이고, 다음 쪽 · 이전 쪽으로 넘긴다', async () => {
      const user = userEvent.setup();
      const app = await renderHistory({
        answer: (request) =>
          success(found(TWO_CALLS, { page: Number(request.query.get('page')), total: 120 })),
      });
      await screen.findByRole('table');
      const previous = within(list()).getByRole('button', { name: '이전 쪽' });
      const next = within(list()).getByRole('button', { name: '다음 쪽' });

      expect(pager()).toHaveTextContent('1–50 / 120건');
      expect(previous).toBeDisabled();

      await user.click(next);
      await waitFor(() => {
        expect(pager()).toHaveTextContent('51–100 / 120건');
      });

      expect(historyRequests(app.server).at(-1)).toMatchObject({ page: '1' });

      await user.click(next);
      await waitFor(() => {
        expect(pager()).toHaveTextContent('101–120 / 120건');
      });

      expect(next).toBeDisabled();

      await user.click(previous);
      await waitFor(() => {
        expect(pager()).toHaveTextContent('51–100 / 120건');
      });
    });

    it('쪽을 넘기면 목록을 처음부터 보인다', async () => {
      const user = userEvent.setup();
      await renderHistory({ answer: () => success(found(TWO_CALLS, { total: 120 })) });
      await screen.findByRole('table');
      scroller().scrollTop = 300;

      await user.click(within(list()).getByRole('button', { name: '다음 쪽' }));

      expect(scroller().scrollTop).toBe(0);
    });
  });

  it('맞는 통화가 없으면 "통화 없음"과 0건을 보인다', async () => {
    await renderHistory({ answer: () => success(found([])) });

    expect(await within(list()).findByText('통화 없음')).toBeInTheDocument();
    expect(within(list()).queryByRole('table')).toBeNull();
    expect(pager()).toHaveTextContent(/^0건$/);
    expect(within(list()).getByRole('button', { name: '다음 쪽' })).toBeDisabled();
  });

  it('처음 받는 동안에는 받는 중이라고 보이고 쪽 넘기기는 없다', async () => {
    const held = holdAnswers();
    await renderHistory({ answer: held.responder });

    expect(within(list()).getByRole('status', { name: '불러오는 중' })).toBeInTheDocument();
    expect(pager()).toBeNull();

    held.answer(success(found(TWO_CALLS)));

    expect(await screen.findByRole('table')).toBeInTheDocument();
    expect(within(list()).queryByRole('status')).toBeNull();
  });

  it('받지 못하면 못 받았다고 알리고, "다시 불러오기"를 누르면 다시 받는다', async () => {
    const user = userEvent.setup();
    const app = await renderHistory({ answer: () => failure(503, 'INTERNAL_SERVER_ERROR') });

    expect(await within(list()).findByRole('alert')).toHaveTextContent('통화를 불러오지 못했어요');
    expect(pager()).toBeNull();

    app.server.on('GET', '/v1/desk/calls', () => success(found(TWO_CALLS)));
    await user.click(within(list()).getByRole('button', { name: '다시 불러오기' }));

    expect(await screen.findByRole('table')).toBeInTheDocument();
    expect(within(list()).queryByRole('alert')).toBeNull();
  });
});

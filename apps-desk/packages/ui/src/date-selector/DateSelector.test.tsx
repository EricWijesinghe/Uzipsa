import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { userEvent } from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';

import { DateSelector } from './DateSelector';
import { toYmd } from './dates';

import type { DateRange } from './dates';
import type { Mock } from 'vitest';

const today = new Date(2026, 10, 10);
const day = (date: number): Date => new Date(2026, 10, date);
const single = (date: number): DateRange => ({ from: day(date), to: day(date) });

function setup(
  value: DateRange,
  min?: Date,
): { onChange: Mock<(range: DateRange) => void>; user: ReturnType<typeof userEvent.setup> } {
  const onChange = vi.fn<(range: DateRange) => void>();
  render(
    <DateSelector
      value={value}
      today={today}
      {...(min === undefined ? {} : { min })}
      countFor={(date) => (date.getDate() === 5 ? 12 : 0)}
      countLabel={(count) => `통화 ${count}건`}
      onChange={onChange}
    />,
  );
  return { onChange, user: userEvent.setup() };
}

function lastRange(onChange: Mock<(range: DateRange) => void>): string[] {
  const range = onChange.mock.lastCall?.[0];
  return range === undefined ? [] : [toYmd(range.from), toYmd(range.to)];
}

// 달력은 열린 뒤에 고른 날짜로 초점을 옮긴다. 그때까지 기다려야 뒤따르는 키 입력이 달력으로 간다.
async function openCalendar(user: ReturnType<typeof userEvent.setup>): Promise<HTMLElement> {
  await user.click(screen.getByRole('button', { name: /11월/ }));
  const calendar = await screen.findByRole('dialog', { name: '날짜 고르기' });
  await waitFor(() => {
    expect(document.activeElement).toHaveAttribute('data-day');
  });
  return calendar;
}

describe('DateSelector — 버튼 줄', () => {
  it('고른 날짜와 오늘 표시를 보인다', () => {
    setup(single(10));

    expect(screen.getByRole('button', { name: /11월 10일 \(화\)/ })).toHaveTextContent('오늘');
  });

  it('기간이면 양 끝과 일수를 보인다', () => {
    setup({ from: day(3), to: day(8) });

    expect(screen.getByRole('button', { name: /11월 3일 ~ 11월 8일/ })).toHaveTextContent('6일');
  });

  it('왼쪽 화살표는 전날로 옮긴다', async () => {
    const { onChange, user } = setup(single(5));

    await user.click(screen.getByRole('button', { name: '전날' }));

    expect(lastRange(onChange)).toStrictEqual(['2026-11-04', '2026-11-04']);
  });

  it('기간이면 그 길이만큼 옮긴다', async () => {
    const { onChange, user } = setup({ from: day(4), to: day(6) });

    await user.click(screen.getByRole('button', { name: '이전 3일' }));

    expect(lastRange(onChange)).toStrictEqual(['2026-11-01', '2026-11-03']);
  });

  it('오늘에서는 다음 날로 갈 수 없다', () => {
    setup(single(10));

    expect(screen.getByRole('button', { name: '다음 날' })).toBeDisabled();
    expect(screen.getByRole('button', { name: '전날' })).toBeEnabled();
  });

  it('min 에서는 전날로 갈 수 없다', () => {
    setup(single(3), day(3));

    expect(screen.getByRole('button', { name: '전날' })).toBeDisabled();
  });
});

describe('DateSelector — 달력', () => {
  it('열면 고른 날짜에 초점이 가고, 날짜를 누르면 그날을 고르고 닫힌다', async () => {
    const { onChange, user } = setup(single(10));
    const calendar = await openCalendar(user);

    expect(within(calendar).getByRole('button', { name: '11월 10일 화요일' })).toHaveFocus();
    await user.click(within(calendar).getByRole('button', { name: '11월 3일 화요일' }));

    expect(lastRange(onChange)).toStrictEqual(['2026-11-03', '2026-11-03']);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('오늘 뒤의 날짜는 누를 수 없다', async () => {
    const { user } = setup(single(10));
    const calendar = await openCalendar(user);

    expect(within(calendar).getByRole('button', { name: '11월 11일 수요일' })).toBeDisabled();
    expect(within(calendar).getByRole('button', { name: '다음 달' })).toBeDisabled();
  });

  it('건수가 있는 날은 이름에 건수가 붙는다', async () => {
    const { user } = setup(single(10));
    const calendar = await openCalendar(user);

    expect(
      within(calendar).getByRole('button', { name: '11월 5일 목요일, 통화 12건' }),
    ).toBeInTheDocument();
  });

  it('Shift 를 누른 채 누르면 고른 날부터 그날까지가 기간이 된다', async () => {
    const { onChange, user } = setup(single(3));
    const calendar = await openCalendar(user);

    await user.keyboard('{Shift>}');
    await user.click(within(calendar).getByRole('button', { name: '11월 8일 일요일' }));
    await user.keyboard('{/Shift}');

    expect(lastRange(onChange)).toStrictEqual(['2026-11-03', '2026-11-08']);
  });

  it('끌면 누른 날부터 놓은 날까지가 기간이 된다', async () => {
    const { onChange, user } = setup(single(10));
    const calendar = await openCalendar(user);

    fireEvent.pointerDown(within(calendar).getByRole('button', { name: '11월 6일 금요일' }), {
      button: 0,
    });
    fireEvent.pointerEnter(within(calendar).getByRole('button', { name: '11월 4일 수요일' }));
    expect(within(calendar).getByText('11월 4일 ~ 11월 6일 · 3일')).toBeInTheDocument();
    fireEvent.pointerUp(window);

    expect(lastRange(onChange)).toStrictEqual(['2026-11-04', '2026-11-06']);
  });

  it('자주 쓰는 기간을 누르면 그 기간을 고른다', async () => {
    const { onChange, user } = setup(single(10));
    const calendar = await openCalendar(user);

    expect(
      within(calendar).getByRole('button', { name: '오늘', pressed: true }),
    ).toBeInTheDocument();
    await user.click(within(calendar).getByRole('button', { name: '최근 7일' }));

    expect(lastRange(onChange)).toStrictEqual(['2026-11-04', '2026-11-10']);
  });

  it('화살표 키로 날짜를 옮기고 Enter 로 고른다', async () => {
    const { onChange, user } = setup(single(10));
    const calendar = await openCalendar(user);

    await user.keyboard('{ArrowLeft}{ArrowUp}');
    expect(within(calendar).getByRole('button', { name: '11월 2일 월요일' })).toHaveFocus();
    await user.keyboard('{Enter}');

    expect(lastRange(onChange)).toStrictEqual(['2026-11-02', '2026-11-02']);
  });

  it('PageUp 으로 앞 달로 가면 달력도 그 달을 보인다', async () => {
    const { user } = setup(single(10));
    const calendar = await openCalendar(user);

    await user.keyboard('{PageUp}');

    expect(within(calendar).getByText('2026년 10월')).toBeInTheDocument();
    expect(within(calendar).getByRole('button', { name: '10월 10일 토요일' })).toHaveFocus();
  });

  it('화살표 키는 오늘을 넘어가지 않는다', async () => {
    const { user } = setup(single(10));
    const calendar = await openCalendar(user);

    await user.keyboard('{ArrowRight}{ArrowDown}');

    expect(within(calendar).getByRole('button', { name: '11월 10일 화요일' })).toHaveFocus();
  });

  it('달 버튼으로 앞 달을 본다', async () => {
    const { user } = setup(single(10));
    const calendar = await openCalendar(user);

    await user.click(within(calendar).getByRole('button', { name: '이전 달' }));

    expect(within(calendar).getByText('2026년 10월')).toBeInTheDocument();
  });

  it('Esc 로 닫으면 고른 날짜는 그대로다', async () => {
    const { onChange, user } = setup(single(10));
    await openCalendar(user);

    await user.keyboard('{Escape}');

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(onChange).not.toHaveBeenCalled();
  });
});

describe('단추의 폭 · 긴 기간', () => {
  it('자리만 잡는 견본은 글자로 넣지 않는다. 단추의 글은 보이는 것뿐이다', () => {
    setup({ from: day(4), to: day(10) });
    const button = screen.getByRole('button', { name: /11월 4일 ~ 11월 10일/ });

    expect(button).toHaveTextContent('11월 4일 ~ 11월 10일최근 7일');
    expect(button.querySelector('.datesel__main')).toHaveAttribute(
      'data-wide',
      '12월 28일 ~ 12월 28일',
    );
    expect(button.querySelector('.datesel__note')).toHaveAttribute('data-wide', '최근 7일');
  });

  it('긴 기간을 보는 화면에서는 달 단위의 빠른 선택이 붙는다', async () => {
    const onChange = vi.fn<(range: DateRange) => void>();
    const user = userEvent.setup();
    render(<DateSelector value={single(10)} today={today} longPresets onChange={onChange} />);

    const calendar = await openCalendar(user);
    await user.click(within(calendar).getByRole('button', { name: '최근 3개월' }));

    expect(lastRange(onChange)).toStrictEqual(['2026-08-11', '2026-11-10']);
  });

  it('켜지 않으면 달 단위의 빠른 선택은 없다', async () => {
    const { user } = setup(single(10));

    const calendar = await openCalendar(user);

    expect(within(calendar).queryByRole('button', { name: '최근 3개월' })).not.toBeInTheDocument();
  });
});

import { describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, render, screen } from '@testing-library/react-native';
import { Pressable, StyleSheet, Text } from 'react-native';

import {
  BottomSheet,
  ConfirmDialog,
  DataRow,
  EmptyState,
  ErrorRetry,
  FilterChips,
  InfoRow,
  ListRow,
  MIN_TOUCH,
  MonthCalendar,
  PageHeader,
  PayCard,
  SecondaryButton,
  StatusPill,
  statusHues,
  TOAST_MS,
  ToastProvider,
  useToast,
  weekdayNames,
} from '../src';

describe('V1 components', () => {
  it('presses the secondary button unless disabled', async () => {
    const onPress = jest.fn();
    await render(
      <>
        <SecondaryButton label="다시 시도" onPress={onPress} />
        <SecondaryButton label="끔" onPress={onPress} disabled />
      </>,
    );
    await fireEvent.press(screen.getByRole('button', { name: '다시 시도' }));
    expect(onPress).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('button', { name: '끔' }).props.accessibilityState).toMatchObject({ disabled: true });
  });

  it('colours a status pill with its pair', async () => {
    await render(<StatusPill tone="requested" label="결제 요청" />);
    const pill = screen.getByText('결제 요청');
    expect(pill.props.style).toEqual(
      expect.arrayContaining([expect.objectContaining({ color: statusHues.requested.text })]),
    );
  });

  it('selects a filter chip', async () => {
    const onChange = jest.fn();
    const options = [
      { key: 'all', label: '전체' },
      { key: 'paid', label: '결제 완료' },
    ] as const;
    await render(<FilterChips options={options} value="all" onChange={onChange} />);
    expect(screen.getByRole('button', { name: '전체' }).props.accessibilityState).toMatchObject({ selected: true });
    await fireEvent.press(screen.getByText('결제 완료'));
    expect(onChange).toHaveBeenCalledWith('paid');
  });

  it('gives each chip a real 44 pt target, since the web ignores hitSlop', async () => {
    await render(<FilterChips options={[{ key: 'all', label: '전체' }]} value="all" onChange={jest.fn()} />);
    const chip = screen.getByRole('button', { name: '전체' });
    expect(chip.props.hitSlop).toBeUndefined();
    expect(StyleSheet.flatten(chip.props.style)).toMatchObject({ minHeight: MIN_TOUCH, marginVertical: -4 });
  });

  it('shows a pay card with its button, or closed without one', async () => {
    const onPress = jest.fn();
    await render(
      <PayCard
        title="결제 요청"
        amount="80,000원"
        visit="11월 28일 (토) 오전 9시"
        notes={['48시간 안에 결제해 주세요']}
        action={{ label: '결제하기', onPress }}
      />,
    );
    await fireEvent.press(screen.getByRole('button', { name: '결제하기' }));
    expect(onPress).toHaveBeenCalled();
    expect(screen.getByText('48시간 안에 결제해 주세요')).toBeTruthy();
  });

  it('shows a closed pay card without a button', async () => {
    await render(
      <>
        <PayCard title="결제 요청" amount="80,000원" visit="v" closedLabel="취소된 요청이에요" />
        <InfoRow label="결제 금액" value="70,000원" strong />
      </>,
    );
    expect(screen.getByText('취소된 요청이에요')).toBeTruthy();
    expect(screen.queryByRole('button')).toBeNull();
    expect(screen.getByText('70,000원')).toBeTruthy();
  });

  it('keeps a row label whole beside a long value', async () => {
    await render(<InfoRow label="Coupons" value={'A very long value '.repeat(6)} />);
    const label = StyleSheet.flatten(screen.getByText('Coupons').props.style);
    const value = screen.getByText(/A very long value/);
    expect(label.flexShrink).toBe(0);
    expect(value.props.numberOfLines).toBe(2);
    expect(StyleSheet.flatten(value.props.style).flexShrink).toBe(1);
  });

  it('keeps a list row title at least 40% wide and caps the trailing value at half', async () => {
    await render(<ListRow title="Coupons" trailing={<Text numberOfLines={1}>{'12345 coupons '.repeat(5)}</Text>} />);
    // The nearest box above the text that sets the given width rule.
    const boxWith = (node: ReturnType<typeof screen.getByText>, key: string) => {
      for (let n = node.parent; n; n = n.parent) {
        const style = StyleSheet.flatten(n.props.style) as Record<string, unknown> | undefined;
        if (style && key in style) return style;
      }
      return undefined;
    };
    expect(boxWith(screen.getByText('Coupons'), 'minWidth')?.minWidth).toBe('40%');
    expect(boxWith(screen.getByText(/12345 coupons/), 'maxWidth')).toMatchObject({ flexShrink: 1, maxWidth: '50%' });
  });

  it('closes a bottom sheet', async () => {
    const onClose = jest.fn();
    const { unmount } = await render(
      <BottomSheet visible title="쿠폰" onClose={onClose} closeLabel="닫기">
        <Text>목록</Text>
      </BottomSheet>,
    );
    expect(screen.getByText('목록')).toBeTruthy();
    // The glass sheet names both its scrim and its close button 닫기.
    await fireEvent.press(screen.getAllByRole('button', { name: '닫기' })[0]!);
    expect(onClose).toHaveBeenCalled();
    await unmount();
  });

  it('answers a confirm dialog', async () => {
    const onConfirm = jest.fn();
    const onCancel = jest.fn();
    const { unmount } = await render(
      <ConfirmDialog
        visible
        title="결제 금액 확인"
        body="쿠폰 할인 후 금액이에요"
        confirmLabel="결제하기"
        cancelLabel="취소"
        onConfirm={onConfirm}
        onCancel={onCancel}
      />,
    );
    await fireEvent.press(screen.getByRole('button', { name: '결제하기' }));
    await fireEvent.press(screen.getByText('취소'));
    expect(onConfirm).toHaveBeenCalled();
    expect(onCancel).toHaveBeenCalled();
    await unmount();
  });

  it('renders the page header, error, empty and data rows', async () => {
    const onRetry = jest.fn();
    const onRow = jest.fn();
    await render(
      <>
        <PageHeader title="상담함" hint="고객 상담" right={<Text>오른쪽</Text>} />
        <ErrorRetry message="문제가 생겼어요" retryLabel="다시 시도" onRetry={onRetry} />
        <EmptyState message="아직 내용이 없어요" />
        <DataRow cells={[{ text: '오전 9시' }, { text: 'U-1', muted: true, flex: 2 }]} onPress={onRow} />
      </>,
    );
    expect(screen.getByRole('header', { name: '상담함' })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '다시 시도' }));
    await fireEvent.press(screen.getByText('U-1'));
    expect(onRetry).toHaveBeenCalled();
    expect(onRow).toHaveBeenCalled();
    expect(screen.getByText('아직 내용이 없어요')).toBeTruthy();
  });

  it('shows a toast and hides it after three seconds', async () => {
    jest.useFakeTimers();
    function Shower() {
      const show = useToast();
      return (
        <Pressable onPress={() => show('저장했어요')}>
          <Text>저장</Text>
        </Pressable>
      );
    }
    try {
      const { unmount } = await render(
        <ToastProvider>
          <Shower />
        </ToastProvider>,
      );
      await fireEvent.press(screen.getByText('저장'));
      await fireEvent.press(screen.getByText('저장'));
      expect(screen.getByText('저장했어요')).toBeTruthy();
      await act(async () => {
        jest.advanceTimersByTime(TOAST_MS);
      });
      expect(screen.queryByText('저장했어요')).toBeNull();
      await fireEvent.press(screen.getByText('저장'));
      unmount();
    } finally {
      jest.useRealTimers();
    }
  });
});

describe('MonthCalendar', () => {
  it('names weekdays Sunday first', () => {
    expect(weekdayNames('ko')).toEqual(['일', '월', '화', '수', '목', '금', '토']);
    expect(weekdayNames('en')[0]).toBe('S');
  });

  it('shows counts, picks a day and moves months', async () => {
    const onSelect = jest.fn();
    const onMonth = jest.fn();
    await render(
      <MonthCalendar
        year={2026}
        month={11}
        today="2026-11-26"
        selected="2026-11-27"
        counts={{ '2026-11-27': 2 }}
        lang="ko"
        labels={{ title: '2026년 11월', prev: '이전 달', next: '다음 달', count: (d, n) => `${d}, ${n}건` }}
        onSelect={onSelect}
        onMonth={onMonth}
      />,
    );
    expect(screen.getByText('2026년 11월')).toBeTruthy();
    // Each weekday name fills its column like the day cells under it.
    expect(StyleSheet.flatten(screen.getByText('수').props.style)).toMatchObject({ flex: 1 });
    const day = screen.getByRole('button', { name: '2026-11-27, 2건' });
    expect(day.props.accessibilityState).toMatchObject({ selected: true });
    await fireEvent.press(day);
    expect(onSelect).toHaveBeenCalledWith('2026-11-27');
    await fireEvent.press(screen.getByRole('button', { name: '‹ 이전 달' }));
    await fireEvent.press(screen.getByRole('button', { name: '다음 달 ›' }));
    expect(onMonth.mock.calls).toEqual([[-1], [1]]);
    expect(screen.getAllByText('2')).toHaveLength(2); // day 2 and the count under the 27th
  });
});

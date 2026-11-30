import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, render, renderHook, screen } from '@testing-library/react-native';
import { AccessibilityInfo, StyleSheet, Text, View } from 'react-native';

import {
  GlassButton,
  GlassCard,
  GlassDialog,
  GlassHeader,
  GlassProvider,
  GlassSheet,
  GlassSurface,
  GlassTabBar,
  useGlass,
  useHeld,
  usePresence,
  useStacked,
  watchNative,
} from '../src/glass';
import { light } from '../src/tokens';

function TierProbe() {
  const { tier, solid, setSolid } = useGlass();
  return (
    <Text onPress={() => setSolid(!solid)}>
      {tier} {solid ? 'solid' : 'glass'}
    </Text>
  );
}

afterEach(() => {
  jest.restoreAllMocks();
  jest.useRealTimers();
});

describe('GlassProvider', () => {
  it('is solid outside a provider', async () => {
    await render(<TierProbe />);
    expect(screen.getByText('S glass')).toBeTruthy();
  });

  it('goes solid when the in-app switch is on, and back', async () => {
    await render(
      <GlassProvider>
        <TierProbe />
      </GlassProvider>,
    );
    // The jest preset is iOS, and jest-expo's mock reports Liquid Glass.
    await fireEvent.press(await screen.findByText('G1 glass'));
    expect(screen.getByText('S solid')).toBeTruthy();
    await fireEvent.press(screen.getByText('S solid'));
    expect(screen.getByText('G1 glass')).toBeTruthy();
  });

  it('goes solid under reduce transparency', async () => {
    jest.spyOn(AccessibilityInfo, 'isReduceTransparencyEnabled').mockResolvedValue(true);
    await render(
      <GlassProvider>
        <TierProbe />
      </GlassProvider>,
    );
    expect(await screen.findByText('S glass')).toBeTruthy();
  });

  it('follows accessibility changes and stops when unsubscribed', async () => {
    const handlers: Record<string, (v: boolean) => void> = {};
    const remove = jest.fn();
    jest.spyOn(AccessibilityInfo, 'addEventListener').mockImplementation(((name: string, f: (v: boolean) => void) => {
      handlers[name] = f;
      return { remove };
    }) as unknown as typeof AccessibilityInfo.addEventListener);
    const set = jest.fn();
    const stop = watchNative(set, false);
    handlers.highTextContrastChanged?.(true);
    expect(set).toHaveBeenLastCalledWith(expect.objectContaining({ highContrast: true }));
    handlers.reduceMotionChanged?.(true);
    expect(set).toHaveBeenLastCalledWith(expect.objectContaining({ reduceMotion: true }));
    stop();
    handlers.reduceTransparencyChanged?.(true);
    expect(set).not.toHaveBeenLastCalledWith(expect.objectContaining({ reduceTransparency: true }));
    expect(remove).toHaveBeenCalledTimes(3);
  });
});

describe('GlassSurface and chrome', () => {
  it('draws no glass inside glass', async () => {
    await render(
      <GlassProvider forceSolid>
        <GlassSurface material="bar" edge="right" testID="rail">
          <GlassSurface material="bar" testID="inner" />
        </GlassSurface>
      </GlassProvider>,
    );
    expect(StyleSheet.flatten(screen.getByTestId('rail').props.style).backgroundColor).toBe(light.surface);
    expect(StyleSheet.flatten(screen.getByTestId('inner').props.style).backgroundColor).toBeUndefined();
  });

  it('renders the header, card and bar button', async () => {
    const onPress = jest.fn();
    await render(
      <GlassProvider>
        <GlassHeader>
          <GlassButton accessibilityLabel="메뉴" onPress={onPress}>
            <View />
          </GlassButton>
        </GlassHeader>
        <GlassTabBar>
          <Text>탭</Text>
        </GlassTabBar>
        <GlassCard>
          <Text>종이 카드</Text>
        </GlassCard>
        <GlassCard variant="glass">
          <Text>사진 위 캡션</Text>
        </GlassCard>
      </GlassProvider>,
    );
    await fireEvent.press(screen.getByRole('button', { name: '메뉴' }));
    expect(onPress).toHaveBeenCalledTimes(1);
    expect(screen.getByText('종이 카드')).toBeTruthy();
    expect(screen.getByText('사진 위 캡션')).toBeTruthy();
  });
});

describe('GlassDialog', () => {
  const props = {
    title: '환불할까요?',
    body: '결제 금액 전액이 돌아가요.',
    confirmLabel: '환불',
    cancelLabel: '닫기',
  };

  it('stays mounted through its exit, hidden from queries and touch at once', async () => {
    jest.useFakeTimers();
    const onConfirm = jest.fn();
    const onCancel = jest.fn();
    const { rerender } = await render(
      <GlassProvider>
        <GlassDialog visible {...props} onConfirm={onConfirm} onCancel={onCancel} />
      </GlassProvider>,
    );
    // Present from the first frame: callers query it right after opening.
    expect(screen.getByText('환불할까요?')).toBeTruthy();
    await act(() => jest.advanceTimersByTime(100));
    await fireEvent.press(screen.getByRole('button', { name: '환불' }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
    await fireEvent.press(screen.getByRole('button', { name: '닫기' }));
    expect(onCancel).toHaveBeenCalledTimes(1);

    await rerender(
      <GlassProvider>
        <GlassDialog visible={false} {...props} onConfirm={onConfirm} onCancel={onCancel} />
      </GlassProvider>,
    );
    expect(screen.queryByText('환불할까요?')).toBeNull();
    expect(screen.getByText('환불할까요?', { includeHiddenElements: true })).toBeTruthy();
    await act(() => jest.advanceTimersByTime(1000));
    expect(screen.queryByText('환불할까요?', { includeHiddenElements: true })).toBeNull();
  });

  it('re-opens mid-exit without unmounting', async () => {
    jest.useFakeTimers();
    const ui = (visible: boolean) => (
      <GlassProvider>
        <GlassDialog visible={visible} {...props} onConfirm={jest.fn()} onCancel={jest.fn()} />
      </GlassProvider>
    );
    const { rerender } = await render(ui(true));
    await act(() => jest.advanceTimersByTime(100));
    await rerender(ui(false));
    await act(() => jest.advanceTimersByTime(50));
    await rerender(ui(true));
    await act(() => jest.advanceTimersByTime(1000));
    expect(screen.getByText('환불할까요?')).toBeTruthy();
  });

  it('keeps showing what it showed while it fades, and ignores Escape and back', async () => {
    jest.useFakeTimers();
    const onCancel = jest.fn();
    const ui = (visible: boolean, title: string) => (
      <GlassProvider>
        <GlassDialog visible={visible} {...props} title={title} onConfirm={jest.fn()} onCancel={onCancel} />
      </GlassProvider>
    );
    const { rerender } = await render(ui(true, '환불할까요?'));
    await act(() => jest.advanceTimersByTime(100));
    await fireEvent(screen.root!, 'requestClose');
    expect(onCancel).toHaveBeenCalledTimes(1);
    // The caller clears the state the title came from as it closes.
    await rerender(ui(false, ''));
    expect(screen.getByText('환불할까요?', { includeHiddenElements: true })).toBeTruthy();
    await fireEvent(screen.root!, 'requestClose');
    expect(onCancel).toHaveBeenCalledTimes(1);
  });

  it('never mounts when closed from the start', async () => {
    await render(
      <GlassProvider>
        <GlassDialog visible={false} {...props} onConfirm={jest.fn()} onCancel={jest.fn()} />
      </GlassProvider>,
    );
    expect(screen.queryByText('환불할까요?', { includeHiddenElements: true })).toBeNull();
  });
});

describe('overlay hooks', () => {
  it('holds the last value through the exit, then lets go', async () => {
    jest.useFakeTimers();
    const { result, rerender } = await renderHook(({ v }: { v: string | null }) => useHeld(v), {
      initialProps: { v: null as string | null },
    });
    expect(result.current).toBeNull();
    await rerender({ v: 'a' });
    await act(() => jest.advanceTimersByTime(100));
    expect(result.current).toBe('a');
    await rerender({ v: null });
    expect(result.current).toBe('a');
    await act(() => jest.advanceTimersByTime(1000));
    expect(result.current).toBeNull();
  });

  it('shows page chrome at once, and still fades it out and back in', async () => {
    jest.useFakeTimers();
    const { result, rerender } = await renderHook(({ on }: { on: boolean }) => usePresence(on, 280, false), {
      initialProps: { on: true },
    });
    expect(result.current).toEqual({ mounted: true, phase: 'shown' });
    await rerender({ on: false });
    expect(result.current).toEqual({ mounted: true, phase: 'exiting' });
    await act(() => jest.advanceTimersByTime(280));
    expect(result.current.mounted).toBe(false);
    await rerender({ on: true });
    expect(result.current).toEqual({ mounted: true, phase: 'entering' });
  });

  it('knows an overlay opened over another one', async () => {
    const first = await renderHook(() => useStacked(true));
    const second = await renderHook(({ on }: { on: boolean }) => useStacked(on), { initialProps: { on: false } });
    expect(second.result.current).toBe(false); // not mounted: nothing to stack
    await second.rerender({ on: true });
    expect(first.result.current).toBe(false);
    expect(second.result.current).toBe(true);
    await first.unmount();
    await second.rerender({ on: false });
    await second.rerender({ on: true });
    expect(second.result.current).toBe(false);
  });
});

describe('GlassSheet', () => {
  it('closes from the scrim and from the title row', async () => {
    const onClose = jest.fn();
    await render(
      <GlassProvider>
        <GlassSheet visible title="필터" closeLabel="닫기" onClose={onClose}>
          <Text>내용</Text>
        </GlassSheet>
      </GlassProvider>,
    );
    const closers = screen.getAllByRole('button', { name: '닫기' });
    expect(closers).toHaveLength(2); // scrim + text button
    for (const c of closers) await fireEvent.press(c);
    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it('is a drawer without a title row on the left', async () => {
    await render(
      <GlassProvider>
        <GlassSheet visible side="left" closeLabel="메뉴 닫기" onClose={jest.fn()}>
          <Text>메뉴</Text>
        </GlassSheet>
      </GlassProvider>,
    );
    expect(screen.getAllByRole('button', { name: '메뉴 닫기' })).toHaveLength(1);
    expect(screen.getByText('메뉴')).toBeTruthy();
  });
});

// The flow kit (m36): spring curves, view transitions, presses, rise-in, count-up, the tab bar, and every
// reduce-motion path.
import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, render, screen } from '@testing-library/react-native';
import { AccessibilityInfo, Platform, Text } from 'react-native';

import {
  blurs,
  countAt,
  CountUp,
  flowBack,
  flowCss,
  FlowIn,
  flowName,
  FlowPressable,
  FlowTabBar,
  flowTo,
  showsContent,
  withFlow,
  GlassProvider,
  LiteGlassProvider,
  sheetFlow,
  springLinear,
  stackFlow,
  staggerDelay,
  STRETCH,
  type FlowTabBarProps,
} from '../src/glass';

afterEach(() => {
  jest.restoreAllMocks();
  jest.useRealTimers();
});

const stops = (css: string) =>
  css
    .slice('linear('.length, -1)
    .split(',')
    .map((v) => Number(v));

describe('springs', () => {
  it('play as CSS linear() from 0 to 1; only the bouncy one overshoots', () => {
    for (const name of ['gentle', 'snappy', 'bouncy'] as const) {
      const { css, ms } = springLinear(name);
      const v = stops(css);
      expect(v[0]).toBe(0);
      expect(v.at(-1)).toBe(1);
      expect(ms).toBeGreaterThan(200);
      expect(ms).toBeLessThan(800);
      if (name === 'bouncy') expect(Math.max(...v)).toBeGreaterThan(1);
      else expect(Math.max(...v)).toBeLessThanOrEqual(1.05);
    }
  });

  it('count up easing out, landing on the figure', () => {
    expect(countAt(0, 1000, 0, 700)).toBe(0);
    expect(countAt(0, 1000, 350, 700)).toBeGreaterThan(500);
    expect(countAt(0, 1000, 700, 700)).toBe(1000);
    expect(countAt(200, 100, 9999, 700)).toBe(100);
  });

  it('stagger 30ms apart and stop growing after the sixth', () => {
    expect(staggerDelay(0)).toBe(0);
    expect(staggerDelay(2)).toBe(60);
    expect(staggerDelay(50)).toBe(staggerDelay(6));
    expect(staggerDelay(-1)).toBe(0);
  });
});

describe('screen flow', () => {
  it('stacks slide like iOS with swipe-back from anywhere; sheets spring up', () => {
    expect(stackFlow).toMatchObject({ animation: 'ios_from_right', fullScreenGestureEnabled: true });
    expect(sheetFlow.presentation).toBe('modal');
  });

  it('names shared elements only on the web', () => {
    expect(flowName('svc-kitchen', 'web')).toEqual({ viewTransitionName: 'svc-kitchen' });
    expect(flowName('svc-kitchen', 'ios')).toEqual({});
  });

  it('runs navigation at once on native', () => {
    const go = jest.fn();
    flowTo(go, {}, 'x');
    flowBack(go);
    expect(go).toHaveBeenCalledTimes(2);
  });

  it('on the web grows the tapped element into the target and shrinks it back', async () => {
    const os = Platform.OS;
    const updates: (() => Promise<void> | void)[] = [];
    const head: unknown[] = [];
    const doc = {
      startViewTransition: (u: () => Promise<void> | void) => {
        updates.push(u);
        return { finished: Promise.resolve() };
      },
      head: { appendChild: (n: unknown) => head.push(n) },
      createElement: () => ({ id: '', textContent: '' }),
      getElementById: () => (head.length ? head[0] : null),
    };
    (globalThis as { document?: unknown }).document = doc;
    Object.defineProperty(Platform, 'OS', { value: 'web', configurable: true });
    try {
      const node = { style: { viewTransitionName: '' } };
      const go = jest.fn();
      flowTo(go, node, 'svc-kitchen');
      // Named for the old snapshot, unnamed before the new page renders its own.
      expect(node.style.viewTransitionName).toBe('svc-kitchen');
      expect(go).not.toHaveBeenCalled();
      const done = updates[0]?.();
      expect(node.style.viewTransitionName).toBe('');
      expect(go).toHaveBeenCalled();
      await act(async () => {
        await done;
      });
      expect(head).toHaveLength(1);
      flowBack(go);
      await act(async () => {
        await updates[1]?.();
      });
      expect(node.style.viewTransitionName).toBe('svc-kitchen');
      expect(go).toHaveBeenCalledTimes(2);
    } finally {
      Object.defineProperty(Platform, 'OS', { value: os, configurable: true });
      delete (globalThis as { document?: unknown }).document;
    }
  });

  it('waits for a pushed screen to show words, not its empty container, and wraps the router on the web only', () => {
    expect(showsContent([{ type: 'childList', addedNodes: [{ textContent: '' }] }])).toBe(false);
    expect(showsContent([{ type: 'attributes' }])).toBe(false);
    expect(showsContent([{ type: 'childList', addedNodes: [{ textContent: '예약 상세' }] }])).toBe(true);
    expect(showsContent([{ type: 'childList', removedNodes: [{}] }])).toBe(true);
    const r = { push: jest.fn(), canGoBack: () => true };
    expect(withFlow(r, 'ios')).toBe(r);
    const wrapped = withFlow(r, 'web');
    wrapped.push('/x'); // no view transitions here: the push runs at once
    expect(r.push).toHaveBeenCalledWith('/x');
    expect(wrapped.canGoBack()).toBe(true);
  });

  it('keeps a crossfade under reduce motion', () => {
    expect(flowCss()).toContain('prefers-reduced-motion: reduce');
    expect(flowCss()).toContain('uz-fade-in');
  });
});

describe('blur', () => {
  it('blurs bars, sheets and dialogs on iOS before Liquid Glass only, never list cards', () => {
    expect(blurs('G2', 'bar')).toBe(true);
    expect(blurs('G2', 'sheet')).toBe(true);
    expect(blurs('G2', 'thin')).toBe(false);
    for (const tier of ['G1', 'W', 'G3', 'G3lite', 'S', null] as const) expect(blurs(tier, 'bar')).toBe(false);
  });
});

function reduceMotion(on: boolean) {
  jest.spyOn(AccessibilityInfo, 'isReduceMotionEnabled').mockResolvedValue(on);
}

describe('flow pieces', () => {
  it('a press gives way and still presses', async () => {
    const onPress = jest.fn();
    await render(
      <LiteGlassProvider on>
        <FlowPressable
          accessibilityRole="button"
          accessibilityLabel="열기"
          onPress={onPress}
          style={{ borderRadius: 16 }}
        >
          <Text>열기</Text>
        </FlowPressable>
      </LiteGlassProvider>,
    );
    const button = screen.getByRole('button', { name: '열기' });
    await fireEvent(button, 'pressIn');
    await fireEvent(button, 'pressOut');
    await fireEvent.press(button);
    expect(onPress).toHaveBeenCalledTimes(1);
  });

  it('rises in with a move, and fades only under reduce motion', async () => {
    reduceMotion(true);
    await render(
      <GlassProvider>
        <FlowIn index={3}>
          <Text>행</Text>
        </FlowIn>
      </GlassProvider>,
    );
    expect(await screen.findByText('행')).toBeTruthy();
    await act(async () => undefined);
    expect(JSON.stringify(screen.toJSON())).not.toContain('translateY');
  });

  it('counts up to the figure; reduce motion shows it at once', async () => {
    const format = (n: number) => `${n}건`;
    await render(
      <GlassProvider>
        <CountUp value={42} format={format} />
      </GlassProvider>,
    );
    expect(screen.getByLabelText('42건')).toBeTruthy();
    expect(await screen.findByText('42건', {}, { timeout: 2000 })).toBeTruthy();

    reduceMotion(true);
    await render(
      <GlassProvider>
        <CountUp value={7} format={format} />
      </GlassProvider>,
    );
    await act(async () => undefined);
    expect(screen.getByText('7건')).toBeTruthy();
  });
});

function tabBar(index: number) {
  const emit = jest.fn(() => ({ defaultPrevented: false }));
  const navigateToTab = jest.fn();
  const icon = ({ focused }: { focused: boolean }) => <Text>{focused ? 'on' : 'off'}</Text>;
  const props: FlowTabBarProps = {
    state: {
      index,
      routes: [
        { key: 'a', name: 'index' },
        { key: 'b', name: 'bookings' },
      ],
    },
    descriptors: {
      a: { options: { title: '홈', tabBarIcon: icon } },
      b: { options: { title: '내 예약', tabBarIcon: icon, tabBarBadge: 2 } },
    },
    emitter: { emit },
    navigateToTab,
    insets: { bottom: 0 },
  };
  return { props, emit, navigateToTab };
}

describe('FlowTabBar', () => {
  it('switches tabs through the navigator and leaves the chosen tab alone', async () => {
    const { props, emit, navigateToTab } = tabBar(0);
    await render(
      <LiteGlassProvider on>
        <FlowTabBar {...props} />
      </LiteGlassProvider>,
    );
    const row = screen.getByRole('button', { name: '홈' }).parent;
    if (!row) throw new Error('no tab row');
    await fireEvent(row, 'layout', {
      nativeEvent: { layout: { width: 400, height: 56 } },
    });
    expect(screen.getByRole('button', { name: '홈' }).props.accessibilityState).toEqual({ selected: true });
    expect(screen.getByText('2')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '내 예약' }));
    expect(navigateToTab).toHaveBeenCalledWith('b');
    await fireEvent.press(screen.getByRole('button', { name: '홈' }));
    expect(emit).toHaveBeenCalledTimes(2);
    expect(navigateToTab).toHaveBeenCalledTimes(1);
  });

  it('floats on glass when on and is the flat bar when glass is off', async () => {
    const { props } = tabBar(1);
    await render(
      <LiteGlassProvider on>
        <FlowTabBar {...props} />
      </LiteGlassProvider>,
    );
    // Floats over the page (which scrolls on under the glass), with no backdrop strip behind it.
    expect(JSON.stringify(screen.toJSON())).toContain('"position":"absolute"');
    expect(JSON.stringify(screen.toJSON())).not.toContain('radial-gradient');
    await render(
      <LiteGlassProvider on={false}>
        <FlowTabBar {...props} />
      </LiteGlassProvider>,
    );
    expect(JSON.stringify(screen.toJSON())).not.toContain('radial-gradient');
    expect(STRETCH).toBeGreaterThan(1);
  });
});

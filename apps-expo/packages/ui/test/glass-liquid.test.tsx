import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, render, renderHook, screen } from '@testing-library/react-native';
import { useState } from 'react';
import { AccessibilityInfo, Animated, Text } from 'react-native';

import { PrimaryButton, SecondaryButton, ToastProvider, useToast } from '../src';
import {
  bounceCss,
  GlassPanel,
  GlassProvider,
  GlassSearch,
  GlassSelect,
  GlassTabs,
  GlassToast,
  GlassToggle,
  LiteGlassProvider,
  labelAlpha,
  liquidLook,
  pageBackdrop,
  PAGE_BACKDROP_STOPS,
  useGlass,
  useSpringTo,
} from '../src/glass';
import { composite } from '../src/glass/tokens';
import { contrast, light, TEXT_CONTRAST } from '../src/tokens';

afterEach(() => {
  jest.restoreAllMocks();
  jest.useRealTimers();
});

/** Every style object in the rendered tree, flattened. */
function styles(): Record<string, unknown>[] {
  const out: Record<string, unknown>[] = [];
  const walk = (n: unknown) => {
    if (!n || typeof n !== 'object') return;
    if (Array.isArray(n)) return n.forEach(walk);
    const node = n as { props?: { style?: unknown }; children?: unknown };
    const flat = (st: unknown): void => {
      if (Array.isArray(st)) st.forEach(flat);
      else if (st && typeof st === 'object') out.push(st as Record<string, unknown>);
    };
    flat(node.props?.style);
    walk(node.children);
  };
  walk(screen.toJSON());
  return out;
}
const hasGlow = () => styles().some((st) => String(st.boxShadow ?? '').includes('rgba(47,107,227'));

describe('liquidLook', () => {
  it('draws nothing on tier S, so the caller keeps its solid look', () => {
    expect(liquidLook('S', 'primary')).toEqual({ body: {}, sheen: {}, rim: {} });
  });
  it('blurs clear glass on the web, but not inside another surface', () => {
    expect(liquidLook('W', 'clear').body.backdropFilter).toContain('blur');
    expect(liquidLook('W', 'clear', { nested: true }).body.backdropFilter).toBeUndefined();
    expect(liquidLook('G3', 'clear').body.backdropFilter).toBeUndefined();
  });
  it('glows a tinted body in its own colour, the owner fill when set', () => {
    expect(String(liquidLook('G2', 'primary').body.boxShadow)).toContain('rgba(47,107,227,0.55)');
    expect(String(liquidLook('G2', 'primary', { fill: '#112233' }).body.boxShadow)).toContain('rgba(17,34,51,0.55)');
    expect(String(liquidLook('G2', 'clear').body.boxShadow)).not.toContain('0.55)');
    expect(String(liquidLook('G2', 'clear', { glow: 'warning' }).body.boxShadow)).toContain('rgba(227,154,45,0.55)');
  });
  it('lets the backdrop through at the edges but keeps labels AA over black, with no credit for blur', () => {
    expect(liquidLook('W', 'clear').body.backgroundColor).toBe('rgba(255,255,255,0.5)');
    expect(String(liquidLook('W', 'clear').body.backgroundImage)).toContain('rgba(255,255,255,0.5) 28%');
    expect(liquidLook('W', 'clear', { card: true }).body.backgroundImage).toBeUndefined();
    for (const tier of ['W', 'G1', 'G2', 'G3', 'G3lite'] as const) {
      const under = composite(labelAlpha(tier), '#000000');
      expect(contrast(light.inkSoft, under)).toBeGreaterThanOrEqual(TEXT_CONTRAST);
    }
  });
  it('keeps the highlight out of the label band', () => {
    expect(String(liquidLook('W', 'primary').sheen.backgroundImage)).toContain('rgba(255,255,255,0) 38%');
    expect(String(liquidLook('W', 'primary').sheen.backgroundImage)).toContain('rgba(0,0,0,0) 62%');
  });
});

describe('glass style selection (owner reference board)', () => {
  it('gives a card a bevelled slab with rainbow only at two corners and a deeper shadow', () => {
    const card = liquidLook('W', 'clear', { card: true });
    const pill = liquidLook('W', 'clear');
    expect(String(card.rim.boxShadow)).toContain('inset 3px 3px 0 1px rgba(255,255,255,1)');
    expect(String(card.rim.boxShadow)).toContain('inset -3px -3px 0 1px rgba(110,130,160,0.20)');
    const glints = String(card.rim.backgroundImage);
    expect(glints.match(/radial-gradient/g)).toHaveLength(2);
    expect(glints).toContain('at 100% 100%');
    expect(glints).toContain('at 0% 0%');
    expect(glints).not.toContain('conic');
    expect(String(card.body.boxShadow)).toContain('0 28px 56px -18px');
    expect(String(pill.body.boxShadow)).not.toContain('0 28px 56px -18px');
    expect(String(card.sheen.backgroundImage)).toContain('155deg');
  });
  it('draws a clear pill with a crisp white rim, a grey-blue cut line and a top streak', () => {
    const pill = liquidLook('W', 'clear');
    expect(String(pill.rim.boxShadow)).toContain('inset 0 0 0 1.75px rgba(255,255,255,0.95)');
    expect(String(pill.rim.boxShadow)).toContain('inset 0 0 0 2.75px rgba(120,140,168,0.30)');
    expect(String(pill.sheen.backgroundImage)).toContain('radial-gradient(38% 16% at 50% 14%');
  });
  it('draws a primary capsule glossy: a top lens band, a darker lower half and a thick bright rim', () => {
    const primary = liquidLook('W', 'primary');
    expect(String(primary.sheen.backgroundImage)).toContain('radial-gradient(96% 64% at 50% 0%');
    expect(String(primary.sheen.backgroundImage)).toContain('rgba(0,10,40,0.16) 100%');
    expect(String(primary.rim.boxShadow)).toContain('inset 0 0 0 1.75px rgba(255,255,255,0.5)');
    expect(primary.body.backgroundColor).toBe(light.fill);
  });
  it('puts the cool page backdrop under glass only, dark enough nowhere to lose AA for page text', () => {
    expect(pageBackdrop('S')).toEqual({});
    for (const tier of ['W', 'G1', 'G2', 'G3', 'G3lite'] as const) {
      expect(String(pageBackdrop(tier).backgroundImage)).toContain('radial-gradient');
    }
    for (const stop of PAGE_BACKDROP_STOPS) {
      expect(contrast(light.inkMuted, stop)).toBeGreaterThanOrEqual(TEXT_CONTRAST);
    }
  });
});

describe('springs', () => {
  it('play as a CSS bounce on the web, and not at all under reduce motion', () => {
    expect(bounceCss(['transform'], false, 'web')).toMatchObject({ transitionProperty: 'transform' });
    expect(bounceCss(['transform'], true, 'web')).toEqual({});
    expect(bounceCss(['transform'], false, 'ios')).toEqual({});
  });
  it('hand the web a plain number and native an Animated value that jumps under reduce motion', async () => {
    const web = await renderHook(({ to }: { to: number }) => useSpringTo(to, false, 'web'), {
      initialProps: { to: 0 },
    });
    await web.rerender({ to: 5 });
    expect(web.result.current).toBe(5);
    const native = await renderHook(({ to }: { to: number }) => useSpringTo(to, true, 'ios'), {
      initialProps: { to: 0 },
    });
    await native.rerender({ to: 5 });
    const value = native.result.current as Animated.Value;
    expect(value).toBeInstanceOf(Animated.Value);
    expect((value as unknown as { __getValue: () => number }).__getValue()).toBe(5);
  });
});

function Tier() {
  return <Text>{useGlass().tier}</Text>;
}

describe('tier and fallback', () => {
  it('lite glass is solid while customer_glass is off, and plain glass without Liquid Glass when on', async () => {
    const { rerender } = await render(
      <LiteGlassProvider on={false}>
        <Tier />
      </LiteGlassProvider>,
    );
    expect(await screen.findByText('S')).toBeTruthy();
    await rerender(
      <LiteGlassProvider on>
        <Tier />
      </LiteGlassProvider>,
    );
    // The jest preset is iOS: no Liquid Glass in the lite provider, so the frosted fallback tier.
    expect(await screen.findByText('G2')).toBeTruthy();
  });

  it('turns the shared buttons liquid inside a provider, and solid again under reduce transparency', async () => {
    await render(
      <GlassProvider>
        <PrimaryButton label="예약하기" onPress={() => undefined} />
      </GlassProvider>,
    );
    await act(async () => undefined);
    expect(hasGlow()).toBe(true);
    jest.spyOn(AccessibilityInfo, 'isReduceTransparencyEnabled').mockResolvedValueOnce(true);
    await render(
      <GlassProvider>
        <PrimaryButton label="예약하기" onPress={() => undefined} />
      </GlassProvider>,
    );
    await act(async () => undefined);
    expect(hasGlow()).toBe(false);
    expect(styles().some((st) => st.backgroundColor === light.fill)).toBe(true);
  });
});

function Board() {
  const [on, setOn] = useState(false);
  const [picked, setPicked] = useState(false);
  const [tab, setTab] = useState<'a' | 'b'>('a');
  return (
    <>
      <GlassToggle accessibilityLabel="알림" value={on} onValueChange={setOn} />
      <GlassSelect label="선택" checked={picked} onChange={setPicked} />
      <GlassTabs
        tabs={[
          { key: 'a', label: '가' },
          { key: 'b', label: '나' },
        ]}
        value={tab}
        onChange={setTab}
      />
      <GlassSearch accessibilityLabel="검색" actionLabel="추가" onAction={() => setOn(true)} />
      <GlassPanel onPress={() => setPicked(true)} accessibilityLabel="카드">
        <Text>카드</Text>
      </GlassPanel>
      <SecondaryButton label="보조" onPress={() => setTab('a')} />
    </>
  );
}

describe('liquid controls', () => {
  it('switch, select, tabs, search action and card work by touch and report their state', async () => {
    await render(
      <GlassProvider>
        <Board />
      </GlassProvider>,
    );
    await fireEvent.press(screen.getByRole('switch', { name: '알림' }));
    expect(screen.getByRole('switch', { name: '알림' }).props.accessibilityState).toMatchObject({ checked: true });
    await fireEvent.press(screen.getByRole('checkbox', { name: '선택' }));
    expect(screen.getByRole('checkbox', { name: '선택' }).props.accessibilityState).toMatchObject({ checked: true });
    await fireEvent.press(screen.getByRole('tab', { name: '나' }));
    expect(screen.getByRole('tab', { name: '나' }).props.accessibilityState).toMatchObject({ selected: true });
    await fireEvent.press(screen.getByRole('button', { name: '보조' }));
    expect(screen.getByRole('tab', { name: '가' }).props.accessibilityState).toMatchObject({ selected: true });
    expect(screen.getByRole('button', { name: '추가' })).toBeTruthy();
    expect(screen.getByRole('button', { name: '카드' })).toBeTruthy();
    // The switch is on: its glass glows green unless a tone is given; the chosen tab is tinted and lit from inside.
    // Each tab measures itself: the chosen glass takes the chosen tab's place and width.
    await fireEvent(screen.getByRole('tab', { name: '가' }), 'layout', {
      nativeEvent: { layout: { x: 0, y: 0, width: 100, height: 44 } },
    });
    expect(styles().some((st) => String(st.boxShadow ?? '').includes('rgba(18,148,108,0.55)'))).toBe(true);
    expect(styles().some((st) => st.backgroundColor === 'rgba(47,107,227,0.1)')).toBe(true);
    expect(styles().some((st) => String(st.boxShadow ?? '').startsWith('inset 0 0 12px 1px rgba(47,107,227'))).toBe(
      true,
    );
  });

  it('a toast stays readable through its exit, then leaves', async () => {
    jest.useFakeTimers();
    const { rerender } = await render(
      <GlassProvider>
        <GlassToast message="저장했어요" />
      </GlassProvider>,
    );
    await act(async () => jest.advanceTimersByTime(50));
    expect(screen.getByText('저장했어요')).toBeTruthy();
    await rerender(
      <GlassProvider>
        <GlassToast message={null} />
      </GlassProvider>,
    );
    expect(screen.getByText('저장했어요')).toBeTruthy();
    await act(async () => jest.advanceTimersByTime(1000));
    expect(screen.queryByText('저장했어요')).toBeNull();
  });

  it('the app toast is glass inside a provider', async () => {
    function Toaster() {
      const toast = useToast();
      return <Text onPress={() => toast('보냈어요')}>보내기</Text>;
    }
    await render(
      <GlassProvider>
        <ToastProvider>
          <Toaster />
        </ToastProvider>
      </GlassProvider>,
    );
    await fireEvent.press(screen.getByText('보내기'));
    expect(screen.getByText('보냈어요')).toBeTruthy();
    expect(hasGlow()).toBe(true); // clear glass that glows and rims in the fill colour
    expect(styles().some((st) => st.borderColor === light.fill)).toBe(true);
  });
});

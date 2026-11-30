import { describe, expect, it, jest } from '@jest/globals';
import { Platform } from 'react-native';

import {
  backdropSupported,
  composite,
  cssEase,
  DIALOG_TEXT,
  easing,
  enterStyle,
  GLASS_TEXT,
  glassAlpha,
  loadSolid,
  overlayStyles,
  overlayTimes,
  pickTier,
  saveSolid,
  spring,
  surfaceStyle,
  TEXT_ALPHA_FLOOR,
  tintColor,
  transition,
  watchMedia,
  type GlassMaterial,
  type GlassPlacement,
  type GlassTier,
  type TierInput,
} from '../src/glass';
import { watchA11y } from '../src/glass/probe';
import { contrast, light, TEXT_CONTRAST } from '../src/tokens';

const MATERIALS = Object.keys(glassAlpha) as GlassMaterial[];
const TIERS: GlassTier[] = ['G1', 'G2', 'W', 'G3', 'G3lite', 'S'];

describe('glass contrast (worst case: tint over the backdrop, no credit for blur)', () => {
  const backdrops = ['#000000', '#FFFFFF', light.fill, light.brand, light.danger];
  for (const material of MATERIALS) {
    for (const tier of TIERS) {
      it(`${material} on ${tier} keeps every allowed text colour at AA`, () => {
        for (const backdrop of backdrops) {
          const under = composite(glassAlpha[material][tier], backdrop);
          for (const text of GLASS_TEXT) expect(contrast(text, under)).toBeGreaterThanOrEqual(TEXT_CONTRAST);
        }
      });
    }
  }

  it.each(TIERS)('dialog on %s also keeps hints and errors at AA', (tier) => {
    for (const backdrop of backdrops) {
      const under = composite(glassAlpha.dialog[tier], backdrop);
      for (const text of DIALOG_TEXT) expect(contrast(text, under)).toBeGreaterThanOrEqual(TEXT_CONTRAST);
    }
  });

  it('keeps every tint at or above the text floor', () => {
    for (const material of MATERIALS) {
      for (const tier of TIERS) expect(glassAlpha[material][tier]).toBeGreaterThanOrEqual(TEXT_ALPHA_FLOOR);
    }
  });

  it('would fail muted text on glass, which is why it is not allowed', () => {
    expect(contrast(light.inkMuted, composite(TEXT_ALPHA_FLOOR, '#000000'))).toBeLessThan(TEXT_CONTRAST);
  });

  it('composites like the WCAG reference', () => {
    expect(composite(1, '#000000')).toBe('#ffffff');
    expect(composite(0, '#123456')).toBe('#123456');
    expect(composite(0.5, '#000000')).toBe('#808080');
    expect(() => composite(0.5, 'black')).toThrow();
  });

  it('is the opaque surface on tier S', () => {
    expect(tintColor('bar', 'S')).toBe(light.surface);
    expect(tintColor('bar', 'W')).toBe('rgba(255,255,255,0.85)');
  });
});

describe('pickTier', () => {
  const base: TierInput = {
    os: 'android',
    liquidGlass: false,
    backdropFilter: false,
    totalMemory: 8 * 1024 ** 3,
    yearClass: 2023,
    apiLevel: 34,
    lowPower: false,
    reduceTransparency: false,
    highContrast: false,
    forceSolid: false,
  };
  it.each<[string, Partial<TierInput>, GlassTier]>([
    ['iOS 26 with Liquid Glass', { os: 'ios', liquidGlass: true, apiLevel: undefined }, 'G1'],
    ['older iOS', { os: 'ios', apiLevel: undefined }, 'G2'],
    ['web with backdrop-filter', { os: 'web', backdropFilter: true }, 'W'],
    ['web without backdrop-filter', { os: 'web' }, 'G3'],
    ['mid Android', {}, 'G3'],
    ['Android under 4 GB', { totalMemory: 3 * 1024 ** 3 }, 'G3lite'],
    ['Android before 2020', { yearClass: 2019 }, 'G3lite'],
    ['Android 11', { apiLevel: 30 }, 'G3lite'],
    ['unknown memory and year', { totalMemory: null, yearClass: null }, 'G3'],
    ['low power on iOS', { os: 'ios', liquidGlass: true, lowPower: true }, 'G3lite'],
    ['reduce transparency', { os: 'ios', liquidGlass: true, reduceTransparency: true }, 'S'],
    ['increased contrast', { os: 'web', backdropFilter: true, highContrast: true }, 'S'],
    ['in-app switch or field tone', { forceSolid: true }, 'S'],
  ])('%s', (_name, patch, tier) => {
    expect(pickTier({ ...base, ...patch })).toBe(tier);
  });
});

describe('surfaceStyle', () => {
  it('blurs on the web, with tint, highlight and hairline', () => {
    const s = surfaceStyle('bar', 'W', 'bottom', false, 'e2') as Record<string, unknown>;
    expect(s.backdropFilter).toBe('blur(24px) saturate(180%)');
    expect(s.backgroundColor).toBe('rgba(255,255,255,0.85)');
    expect(s.borderBottomWidth).toBe(1);
    expect(String(s.boxShadow)).toContain('inset');
    expect(s.backgroundImage).toBeDefined();
  });
  it('is opaque with a strong line under increased contrast', () => {
    const s = surfaceStyle('sheet', 'S', 'right', true) as Record<string, unknown>;
    expect(s).toEqual({ borderRightWidth: 1, borderRightColor: light.inkSoft, backgroundColor: light.surface });
  });
  it('leaves fill and edges to Liquid Glass on iOS 26', () => {
    expect(surfaceStyle('dialog', 'G1', 'top', false, 'e4')).toEqual({ boxShadow: expect.any(String) });
  });
  it('draws no fill inside another surface', () => {
    expect(surfaceStyle('bar', null, 'none', false)).toEqual({});
  });
});

describe('motion', () => {
  it('never overshoots', () => {
    for (const config of Object.values(spring)) {
      if ('dampingRatio' in config) expect(config.dampingRatio).toBeGreaterThanOrEqual(1);
      else expect(config.damping).toBeGreaterThanOrEqual(2 * Math.sqrt(config.stiffness * config.mass));
    }
  });
  it('writes CSS transitions on the web only', () => {
    expect(cssEase(easing.move)).toBe('cubic-bezier(0.2,0,0,1)');
    expect(transition(['opacity'], 200, easing.move, 'web')).toEqual({
      transitionProperty: 'opacity',
      transitionDuration: '200ms',
      transitionTimingFunction: 'cubic-bezier(0.2,0,0,1)',
    });
    expect(transition(['opacity'], 200, easing.move, 'ios')).toEqual({});
  });
  it('moves in from the source, and only fades under reduce motion', () => {
    expect(enterStyle('exiting', { translateY: '100%' }, false, 460)).toMatchObject({
      opacity: 0,
      transform: [{ translateY: '100%' }],
    });
    expect(enterStyle('shown', { translateY: '100%', scale: 0.96 }, false, 460)).toMatchObject({
      opacity: 1,
      transform: [{ translateY: 0 }, { scale: 1 }],
    });
    expect(enterStyle('exiting', { scale: 0.96 }, true, 340)).toEqual({ opacity: 0 });
    // Entering UI is already live for screen readers and taps.
    expect(enterStyle('entering', { scale: 0.96 }, true, 340).opacity).toBeGreaterThan(0);
  });
});

describe('overlays', () => {
  const PLACEMENTS: GlassPlacement[] = ['center', 'bottom', 'left'];
  const ms = (v: unknown) => Number(String(v).replace('ms', ''));

  it('never animates past the unmount, in any placement or motion setting', () => {
    for (const placement of PLACEMENTS) {
      for (const reduced of [false, true]) {
        const { enterMs, exitMs } = overlayTimes(placement, reduced);
        expect(exitMs).toBeLessThan(enterMs);
        const out = overlayStyles('exiting', placement, 'W', reduced, false, 'web');
        for (const part of [out.scrim, out.surface]) {
          const d = (part as Record<string, unknown>).transitionDuration;
          expect(ms(d)).toBeGreaterThan(0);
          expect(ms(d)).toBeLessThanOrEqual(exitMs);
        }
        expect(out.surface.opacity).toBe(0);
        expect(out.scrim.opacity).toBe(0);
      }
    }
    expect(overlayTimes('bottom', true).enterMs).toBe(overlayTimes('center', true).enterMs);
  });

  it('keeps at most one blur layer per overlay on the web', () => {
    const blur = (st: object) => (st as Record<string, unknown>).backdropFilter;
    const dialog = overlayStyles('shown', 'center', 'W', false, false, 'web');
    expect(blur(dialog.scrim)).toBe('blur(8px)');
    expect(blur(dialog.surface)).toBe('none');
    const sheet = overlayStyles('shown', 'bottom', 'W', false, false, 'web');
    expect(blur(sheet.scrim)).toBeUndefined();
    expect(blur(sheet.surface)).toBeUndefined(); // its own material blur stays
    for (const placement of PLACEMENTS) {
      const stacked = overlayStyles('shown', placement, 'W', false, true, 'web');
      expect(blur(stacked.scrim)).toBeUndefined();
      expect(blur(stacked.surface)).toBe('none');
    }
    expect(blur(overlayStyles('shown', 'center', 'G1', false, true, 'ios').surface)).toBeUndefined();
  });
});

describe('probe', () => {
  it('follows the reduce transparency, motion and contrast media queries', () => {
    const lists: Record<string, { matches: boolean; listeners: (() => void)[] }> = {};
    const mm = (q: string) => {
      const l = (lists[q] ??= { matches: q.includes('motion'), listeners: [] });
      return {
        get matches() {
          return l.matches;
        },
        addEventListener: (_t: 'change', f: () => void) => void l.listeners.push(f),
        removeEventListener: (_t: 'change', f: () => void) => void (l.listeners = l.listeners.filter((x) => x !== f)),
      };
    };
    const set = jest.fn();
    const stop = watchMedia(mm, set);
    expect(set).toHaveBeenLastCalledWith({ reduceTransparency: false, reduceMotion: true, highContrast: false });
    const contrastList = lists['(prefers-contrast: more)']!;
    contrastList.matches = true;
    contrastList.listeners.forEach((f) => f());
    expect(set).toHaveBeenLastCalledWith({ reduceTransparency: false, reduceMotion: true, highContrast: true });
    stop();
    expect(contrastList.listeners).toHaveLength(0);
  });

  it('reads the media queries on the web, and nothing where there are none', () => {
    jest.replaceProperty(Platform, 'OS', 'web');
    const set = jest.fn();
    const g = globalThis as { matchMedia?: unknown };
    const before = g.matchMedia;
    try {
      g.matchMedia = undefined;
      expect(() => watchA11y(set)()).not.toThrow();
      expect(set).not.toHaveBeenCalled();
      g.matchMedia = (q: string) => ({
        matches: q.includes('contrast'),
        addEventListener: () => undefined,
        removeEventListener: () => undefined,
      });
      watchA11y(set)();
      expect(set).toHaveBeenLastCalledWith({ reduceTransparency: false, reduceMotion: false, highContrast: true });
    } finally {
      g.matchMedia = before;
      jest.restoreAllMocks();
    }
  });

  it('detects backdrop-filter, prefixed or not', () => {
    expect(backdropSupported({ supports: (p) => p === '-webkit-backdrop-filter' })).toBe(true);
    expect(backdropSupported({ supports: () => false })).toBe(false);
    expect(backdropSupported(undefined)).toBe(false);
  });

  it('persists the in-app solid switch, and survives blocked storage', () => {
    const data = new Map<string, string>();
    const kv = { getItem: (k: string) => data.get(k) ?? null, setItem: (k: string, v: string) => void data.set(k, v) };
    expect(loadSolid(kv)).toBe(false);
    saveSolid(true, kv);
    expect(loadSolid(kv)).toBe(true);
    const blocked = {
      getItem: () => {
        throw new Error('blocked');
      },
      setItem: () => {
        throw new Error('blocked');
      },
    };
    expect(() => saveSolid(false, blocked)).not.toThrow();
    expect(loadSolid(blocked)).toBe(false); // remembered for this session
    expect(loadSolid(undefined)).toBe(false);
  });
});

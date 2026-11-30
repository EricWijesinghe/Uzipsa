// What the device can draw and what its owner asked for: Liquid Glass, backdrop-filter, reduce transparency /
// motion, increased contrast, and the persisted in-app "투명 효과 끄기" switch.
import { isLiquidGlassAvailable } from 'expo-glass-effect';
import { AccessibilityInfo, Platform } from 'react-native';

import type { TierInput } from './tier';

export type A11y = { reduceTransparency: boolean; reduceMotion: boolean; highContrast: boolean };
export const NO_A11Y: A11y = { reduceTransparency: false, reduceMotion: false, highContrast: false };

type MediaList = {
  matches: boolean;
  addEventListener?: (type: 'change', f: () => void) => void;
  removeEventListener?: (type: 'change', f: () => void) => void;
};
export type MatchMedia = (query: string) => MediaList;

// `prefers-contrast: more` also asks for less transparency on the web (spec §7).
const QUERIES: Record<keyof A11y, string> = {
  reduceTransparency: '(prefers-reduced-transparency: reduce)',
  reduceMotion: '(prefers-reduced-motion: reduce)',
  highContrast: '(prefers-contrast: more)',
};

/** Web: the three media queries, followed live. Returns the unsubscribe. */
export function watchMedia(mm: MatchMedia, set: (a: A11y) => void): () => void {
  const lists = (Object.keys(QUERIES) as (keyof A11y)[]).map((k) => [k, mm(QUERIES[k])] as const);
  const emit = () => set(Object.fromEntries(lists.map(([k, l]) => [k, l.matches])) as A11y);
  lists.forEach(([, l]) => l.addEventListener?.('change', emit));
  emit();
  return () => lists.forEach(([, l]) => l.removeEventListener?.('change', emit));
}

/** Native: AccessibilityInfo once, then its change events. Returns the unsubscribe. */
export function watchNative(set: (a: A11y) => void, ios = Platform.OS === 'ios'): () => void {
  let state = NO_A11Y;
  let live = true;
  const patch = (p: Partial<A11y>) => {
    if (!live) return;
    state = { ...state, ...p };
    set(state);
  };
  Promise.all([
    AccessibilityInfo.isReduceTransparencyEnabled(),
    AccessibilityInfo.isReduceMotionEnabled(),
    ios ? AccessibilityInfo.isDarkerSystemColorsEnabled() : AccessibilityInfo.isHighTextContrastEnabled(),
  ]).then(
    ([reduceTransparency, reduceMotion, highContrast]) => patch({ reduceTransparency, reduceMotion, highContrast }),
    // A failed query leaves the defaults (glass on); the change events still apply.
    () => undefined,
  );
  const onContrast = (highContrast: boolean) => patch({ highContrast });
  const subs = [
    AccessibilityInfo.addEventListener('reduceTransparencyChanged', (v) => patch({ reduceTransparency: v })),
    AccessibilityInfo.addEventListener('reduceMotionChanged', (v) => patch({ reduceMotion: v })),
    ios
      ? AccessibilityInfo.addEventListener('darkerSystemColorsChanged', onContrast)
      : AccessibilityInfo.addEventListener('highTextContrastChanged', onContrast),
  ];
  return () => {
    live = false;
    subs.forEach((s) => s.remove());
  };
}

export function watchA11y(set: (a: A11y) => void): () => void {
  if (Platform.OS !== 'web') return watchNative(set);
  const mm = globalThis.matchMedia as MatchMedia | undefined;
  return mm ? watchMedia(mm.bind(globalThis), set) : () => undefined;
}

type Supports = { supports?: (prop: string, value: string) => boolean };

export function backdropSupported(css: Supports | undefined = (globalThis as { CSS?: Supports }).CSS): boolean {
  const ok = css?.supports;
  return !!ok && (ok('backdrop-filter', 'blur(1px)') || ok('-webkit-backdrop-filter', 'blur(1px)'));
}

/**
 * The device half of the tier input.
 * shortcut: expo-device and expo-battery are not installed yet (they ride the spec's R2 native release), so memory,
 * year class and low power read as unknown; Android lite tiering uses the API level only until then.
 */
export function deviceInput(): Omit<TierInput, keyof A11y | 'forceSolid'> {
  return {
    os: Platform.OS,
    liquidGlass: Platform.OS === 'ios' && isLiquidGlassAvailable(),
    backdropFilter: Platform.OS === 'web' && backdropSupported(),
    totalMemory: null,
    yearClass: null,
    apiLevel: Platform.OS === 'android' ? Number(Platform.Version) : undefined,
    lowPower: false,
  };
}

const SOLID_KEY = 'uzipsa.glass.solid';
type KeyValue = { getItem(k: string): string | null; setItem(k: string, v: string): void };

// shortcut: native has no localStorage, so the switch lasts until restart there; persist it with the team app (M3.1).
let remembered = false;

function browserStore(): KeyValue | undefined {
  try {
    return (globalThis as { localStorage?: KeyValue }).localStorage;
  } catch {
    return undefined; // storage blocked by the browser
  }
}

/** The in-app "투명 효과 끄기" switch as last saved. */
export function loadSolid(kv: KeyValue | undefined = browserStore()): boolean {
  try {
    const v = kv?.getItem(SOLID_KEY);
    return v === null || v === undefined ? remembered : v === '1';
  } catch {
    return remembered;
  }
}

export function saveSolid(on: boolean, kv: KeyValue | undefined = browserStore()): void {
  remembered = on;
  try {
    kv?.setItem(SOLID_KEY, on ? '1' : '0');
  } catch {
    // blocked or full storage: the switch still applies until reload
  }
}

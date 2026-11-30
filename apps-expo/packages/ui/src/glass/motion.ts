// Motion tokens (design spec §3.6). Values only: Reanimated ships with a later native release, so the web plays them
// as CSS transitions (compositor-driven, retargeted from the current value when interrupted).
import { Platform, type ViewStyle } from 'react-native';

/** Critically damped only (dampingRatio >= 1): nothing overshoots. */
export const spring = {
  press: { duration: 160, dampingRatio: 1 },
  snappy: { duration: 240, dampingRatio: 1 },
  standard: { duration: 340, dampingRatio: 1 },
  gentle: { duration: 460, dampingRatio: 1 },
  hero: { duration: 600, dampingRatio: 1 },
  gesture: { mass: 1, stiffness: 300, damping: 35 },
} as const;
export const duration = { micro: 120, short: 200, medium: 280, long: 380, reduced: 150, sweep: 900 } as const;
type Curve = readonly [number, number, number, number];
export const easing = {
  enter: [0.05, 0.7, 0.1, 1],
  exit: [0.3, 0, 0.8, 0.15],
  move: [0.2, 0, 0, 1],
} as const satisfies Record<string, Curve>;
/** Exits run at 0.7x the enter time. */
export const EXIT_FACTOR = 0.7;
export const distance = { nudge: 4, rise: 12, toast: 16, maxTravel: 24 } as const;
export const stagger = { step: 30, max: 6 } as const;
export const pressScale = { button: 0.97, card: 0.985, icon: 0.92 } as const;
export const indicator = { showAfter: 200, minVisible: 400 } as const;
export const toneScale = { customer: 1, work: 0.85, field: 0.75, console: 0.8, dev: 0.7 } as const;

export const cssEase = (c: Curve) => `cubic-bezier(${c.join(',')})`;

/**
 * Web: a CSS transition on `props` (react-native-web passes these through). Native: nothing.
 * shortcut: springs play as their bezier on the web and native changes are instant until Reanimated lands (spec R2);
 * the console ships web-only until then.
 */
export function transition(props: string[], ms: number, curve: Curve = easing.move, os = Platform.OS): ViewStyle {
  if (os !== 'web') return {};
  return {
    transitionProperty: props.join(','),
    transitionDuration: `${ms}ms`,
    transitionTimingFunction: cssEase(curve),
  } as ViewStyle;
}

// Motion tokens (design spec §3.6). Values only: Reanimated ships with a later native release, so the web plays them
// as CSS transitions (compositor-driven, retargeted from the current value when interrupted).
import { useEffect, useState } from 'react';
import { Animated, Platform, type ViewStyle } from 'react-native';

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
export type Curve = readonly [number, number, number, number];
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

/**
 * The liquid controls' spring (owner request 2026-12-05): a light overshoot on the toggle knob, the tab indicator,
 * press release and toast entry. The only motion that overshoots; reduce motion drops it.
 */
export const bounce = {
  ms: 420,
  curve: [0.34, 1.35, 0.64, 1] as Curve,
  native: { stiffness: 380, damping: 26, mass: 1 },
} as const;

/** Web: the bounce as a CSS transition on `props`; none under reduce motion (values then change at once). */
export const bounceCss = (props: string[], reduced: boolean, os = Platform.OS): ViewStyle =>
  reduced ? {} : transition(props, bounce.ms, bounce.curve, os);

/**
 * A number that springs to `to`: on native an Animated value driven on the UI thread (transform and opacity only),
 * on the web the plain number for a CSS transition (`bounceCss`). Under reduce motion it jumps.
 */
export function useSpringTo(to: number, reduced: boolean, os = Platform.OS): Animated.Value | number {
  const [value] = useState(() => new Animated.Value(to));
  useEffect(() => {
    if (os === 'web') return undefined;
    if (reduced) {
      value.setValue(to);
      return undefined;
    }
    const run = Animated.spring(value, { toValue: to, useNativeDriver: true, ...bounce.native });
    run.start();
    return () => run.stop();
  }, [to, reduced, os, value]);
  return os === 'web' ? to : value;
}

/**
 * The flow springs (owner, m36: "flowing from one to another everywhere"), as Animated.spring configs on native.
 * gentle: content settling (lists, sheets); snappy: press and indicators; bouncy: the liquid overshoot (= bounce).
 */
export const springs = {
  gentle: { stiffness: 170, damping: 26, mass: 1 },
  snappy: { stiffness: 420, damping: 36, mass: 1 },
  bouncy: bounce.native,
} as const;
export type SpringName = keyof typeof springs;

/**
 * A spring as a CSS `linear()` easing over its settle time, so the web plays the same curve as native (the bezier
 * cannot overshoot and settle). Samples x(t) of a damped spring from 0 to 1 at rest.
 */
export function springLinear(name: SpringName, points = 24): { css: string; ms: number } {
  const { stiffness: k, damping: c, mass: m } = springs[name];
  const w0 = Math.sqrt(k / m);
  const zeta = c / (2 * Math.sqrt(k * m));
  // Settled when the envelope is under 0.1%: e^(-zeta w0 t) < 0.001.
  const settle = Math.log(1000) / (zeta * w0);
  const at = (t: number) => {
    if (zeta >= 1) return 1 - (1 + w0 * t) * Math.exp(-w0 * t);
    const wd = w0 * Math.sqrt(1 - zeta * zeta);
    return 1 - Math.exp(-zeta * w0 * t) * (Math.cos(wd * t) + ((zeta * w0) / wd) * Math.sin(wd * t));
  };
  const stops = Array.from({ length: points + 1 }, (_, i) => (i === points ? 1 : at((settle * i) / points)));
  return { css: `linear(${stops.map((v) => Math.round(v * 1000) / 1000).join(', ')})`, ms: Math.round(settle * 1000) };
}

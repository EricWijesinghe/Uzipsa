// The flow pieces (owner, m36): presses that give way under the finger, content that rises in, skeletons that
// breathe while loading and figures that count up. Transform and opacity only (60fps on a mid Android, native driver);
// reduce motion keeps the fades and drops the movement.
import { useEffect, useRef, useState, type ComponentProps, type ReactNode } from 'react';
import {
  Animated,
  Easing,
  Platform,
  Pressable,
  StyleSheet,
  type GestureResponderEvent,
  type PressableProps,
  type StyleProp,
  type TextStyle,
  type ViewStyle,
} from 'react-native';

import { Txt } from '../text';
import { radii } from '../tokens';
import { bounceCss, distance, duration, easing, pressScale, stagger, transition, useSpringTo } from './motion';
import { useGlass } from './state';

const NATIVE = Platform.OS !== 'web';
const AnimatedPressable = Animated.createAnimatedComponent(Pressable);

const SHEEN = 'rgba(255,255,255,0.22)';

export type FlowPressableProps = Omit<PressableProps, 'style' | 'children'> & {
  style?: StyleProp<ViewStyle>;
  /** How far it gives way: a button (0.97) or a card (0.985). */
  scale?: number;
  children: ReactNode;
};

/**
 * A pressable that scales down with a spring under the finger, lights a soft sheen, and springs back with the liquid
 * overshoot on release. A new press mid-spring retargets from where it is. No ripple.
 */
export function FlowPressable({
  style,
  scale = pressScale.button,
  onPressIn,
  onPressOut,
  children,
  ...rest
}: FlowPressableProps) {
  const { reduceMotion } = useGlass();
  const [down, setDown] = useState(false);
  const s = useSpringTo(down && !reduceMotion ? scale : 1, reduceMotion);
  const sheen = useSpringTo(down ? 1 : 0, reduceMotion);
  const radius = StyleSheet.flatten(style)?.borderRadius ?? 0;
  return (
    <AnimatedPressable
      {...rest}
      onPressIn={(e: GestureResponderEvent) => {
        setDown(true);
        onPressIn?.(e);
      }}
      onPressOut={(e: GestureResponderEvent) => {
        setDown(false);
        onPressOut?.(e);
      }}
      style={[style, { transform: [{ scale: s }] }, bounceCss(['transform'], reduceMotion)]}
    >
      {children}
      <Animated.View
        pointerEvents="none"
        style={[
          StyleSheet.absoluteFill,
          { borderRadius: radius, backgroundColor: SHEEN, opacity: sheen },
          transition(['opacity'], duration.short),
        ]}
      />
    </AnimatedPressable>
  );
}

/** The delay of the `index`th item of a list rising in: 30ms apart, the seventh and later all at once. */
export const staggerDelay = (index: number) => Math.min(Math.max(index, 0), stagger.max) * stagger.step;

/** Fades and rises in on mount, `index` places it in the stagger. Reduce motion: the fade alone. */
export function FlowIn({
  index = 0,
  style,
  children,
}: {
  index?: number;
  style?: StyleProp<ViewStyle>;
  children: ReactNode;
}) {
  const { reduceMotion } = useGlass();
  const [v] = useState(() => new Animated.Value(0));
  useEffect(() => {
    const run = Animated.timing(v, {
      toValue: 1,
      duration: reduceMotion ? duration.reduced : duration.long,
      delay: reduceMotion ? 0 : staggerDelay(index),
      easing: Easing.bezier(...easing.enter),
      useNativeDriver: NATIVE,
    });
    run.start();
    return () => run.stop();
  }, [v, index, reduceMotion]);
  const rise = reduceMotion
    ? []
    : [{ translateY: v.interpolate({ inputRange: [0, 1], outputRange: [distance.rise, 0] }) }];
  return <Animated.View style={[style, { opacity: v, transform: rise }]}>{children}</Animated.View>;
}

const SHIMMER = { low: 0.45, high: 0.9, still: 0.6 } as const;

/** A skeleton block that breathes while its content loads; still under reduce motion. Hidden from screen readers. */
export function Shimmer({
  height,
  width = '100%',
  radius = radii.card,
}: {
  height: number;
  width?: ViewStyle['width'];
  radius?: number;
}) {
  const { reduceMotion } = useGlass();
  const [v] = useState(() => new Animated.Value(SHIMMER.still));
  useEffect(() => {
    if (reduceMotion) return undefined;
    const half = (to: number) =>
      Animated.timing(v, {
        toValue: to,
        duration: duration.sweep / 2,
        easing: Easing.inOut(Easing.ease),
        useNativeDriver: NATIVE,
      });
    const run = Animated.loop(Animated.sequence([half(SHIMMER.high), half(SHIMMER.low)]));
    run.start();
    return () => run.stop();
  }, [v, reduceMotion]);
  return (
    <Animated.View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={[sh.block, { height, width, borderRadius: radius, opacity: reduceMotion ? SHIMMER.still : v }]}
    />
  );
}

/** Where a count-up is at time `t` of `ms`, easing out: fast at first, settling on the figure. */
export function countAt(from: number, to: number, t: number, ms: number): number {
  const p = Math.min(Math.max(t / ms, 0), 1);
  return Math.round(from + (to - from) * (1 - Math.pow(1 - p, 3)));
}

const COUNT_MS = 700;

/**
 * A figure that counts up from 0 when it appears and rolls from the old value when it changes. Screen readers and
 * reduce motion get the figure at once.
 */
export function CountUp({
  value,
  format,
  style,
  ...txt
}: {
  value: number;
  format: (n: number) => string;
  style?: StyleProp<TextStyle>;
} & Omit<ComponentProps<typeof Txt>, 'children' | 'style'>) {
  const { reduceMotion } = useGlass();
  const [shown, setShown] = useState(reduceMotion ? value : 0);
  const from = useRef(shown);
  useEffect(() => {
    if (reduceMotion) {
      from.current = value;
      return undefined;
    }
    const start = Date.now();
    const begin = from.current;
    let frame = 0;
    const tick = () => {
      const t = Date.now() - start;
      const n = t < COUNT_MS ? countAt(begin, value, t, COUNT_MS) : value;
      from.current = n;
      setShown(n);
      if (t < COUNT_MS) frame = requestAnimationFrame(tick);
    };
    frame = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(frame);
  }, [value, reduceMotion]);
  return (
    <Txt {...txt} style={style} accessibilityLabel={format(value)}>
      {format(reduceMotion ? value : shown)}
    </Txt>
  );
}

const sh = StyleSheet.create({
  block: { backgroundColor: 'rgba(23,35,44,0.08)' },
});

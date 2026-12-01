// Team app building blocks over the shared kit: text 2 pt larger and 72 px primary buttons for outdoor, gloved use,
// solid surfaces by default, and motion that only ever fades and glides (design spec §9, tone `field`).
import { useEffect, useState, type ReactNode } from 'react';
import {
  ActivityIndicator,
  Animated,
  Easing,
  Pressable,
  RefreshControl,
  ScrollView,
  StyleSheet,
  View,
  type StyleProp,
  type ViewStyle,
} from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { light, radii, space, Txt, type, useFill, type TxtProps, type Variant } from '@uzipsa/ui';
import {
  distance,
  duration,
  easing,
  EXIT_FACTOR,
  GlassHeader,
  indicator,
  toneScale,
  useGlass,
} from '@uzipsa/ui/src/glass';

/** Text one step up from the shared scale: +2 pt, same line rhythm. */
export const FIELD_STEP = 2;
/** Primary buttons: a thumb in a work glove hits them without looking. */
export const BIG_BUTTON = 72;
/** Every other team-leader target (design spec §7). */
export const LEADER_TOUCH = 56;

/** Size of a variant in the team app. */
export const fieldType = (v: Variant) => ({
  fontSize: type[v].fontSize + FIELD_STEP,
  lineHeight: type[v].lineHeight + FIELD_STEP,
});

export function T({ variant = 'body', style, ...rest }: TxtProps) {
  return <Txt variant={variant} style={[fieldType(variant), style]} {...rest} />;
}

const bezier = (c: readonly [number, number, number, number]) => Easing.bezier(c[0], c[1], c[2], c[3]);

/** How long a team-app motion takes: the field tone (0.75x), or the short reduced fade. */
export const fieldMs = (ms: number, reduceMotion: boolean) =>
  reduceMotion ? duration.reduced : Math.round(ms * toneScale.field);

/** Fades and rises into place once, `delay` ms after mount; reduce motion keeps only a short fade. */
export function FadeIn({
  delay = 0,
  style,
  children,
}: {
  delay?: number;
  style?: StyleProp<ViewStyle>;
  children: ReactNode;
}) {
  const { reduceMotion } = useGlass();
  const [t] = useState(() => new Animated.Value(0));
  useEffect(() => {
    const anim = Animated.timing(t, {
      toValue: 1,
      duration: fieldMs(duration.medium, reduceMotion),
      delay,
      easing: bezier(easing.enter),
      useNativeDriver: true,
    });
    anim.start();
    return () => anim.stop();
  }, [t, delay, reduceMotion]);
  const rise = reduceMotion ? 0 : distance.rise;
  const translateY = t.interpolate({ inputRange: [0, 1], outputRange: [rise, 0] });
  return <Animated.View style={[style, { opacity: t, transform: [{ translateY }] }]}>{children}</Animated.View>;
}

/**
 * Conditional UI (design spec §9.1 #1): fades and rises in when `when` turns true, fades out with what it last showed
 * before it unmounts, and turns back mid-exit from where it is. Children are only read while `when` is true.
 * shortcut: the space it takes appears and goes after the fade, not animated; layout transitions come with Reanimated.
 */
export function Show({ when, children }: { when: boolean; children: ReactNode }) {
  const { reduceMotion } = useGlass();
  const [t] = useState(() => new Animated.Value(when ? 1 : 0));
  const [gone, setGone] = useState(!when);
  const [last, setLast] = useState(children);
  if (when && gone) setGone(false);
  if (when && children !== last) setLast(children);
  useEffect(() => {
    const ms = fieldMs(duration.short, reduceMotion);
    const anim = Animated.timing(t, {
      toValue: when ? 1 : 0,
      duration: when ? ms : Math.round(ms * EXIT_FACTOR),
      easing: bezier(when ? easing.enter : easing.exit),
      useNativeDriver: true,
    });
    anim.start(({ finished }) => {
      if (finished && !when) setGone(true);
    });
    return () => anim.stop();
  }, [t, when, reduceMotion]);
  if (gone && !when) return null;
  const translateY = t.interpolate({ inputRange: [0, 1], outputRange: [reduceMotion ? 0 : distance.nudge, 0] });
  return (
    <Animated.View
      style={{ opacity: t, transform: [{ translateY }] }}
      accessibilityElementsHidden={!when}
      importantForAccessibility={when ? 'auto' : 'no-hide-descendants'}
      pointerEvents={when ? 'auto' : 'none'}
    >
      {when ? children : last}
    </Animated.View>
  );
}

/** The one filled button of a screen, 72 px tall; the press darkens smoothly instead of snapping. */
export function BigButton({
  label,
  onPress,
  disabled = false,
  busy = false,
  outline = false,
}: {
  label: string;
  onPress: () => void;
  disabled?: boolean;
  busy?: boolean;
  /** A 56 pt bordered button for a leader's other actions; the screen keeps one filled button. */
  outline?: boolean;
}) {
  const off = disabled || busy;
  const filled = useFill();
  const fill = outline ? light.surface : filled.fill;
  const ink = outline ? light.ink : filled.label;
  const { reduceMotion } = useGlass();
  const [press] = useState(() => new Animated.Value(0));
  const to = (v: number) =>
    Animated.timing(press, {
      toValue: v,
      duration: fieldMs(duration.micro, reduceMotion),
      easing: bezier(easing.move),
      useNativeDriver: true,
    }).start();
  const opacity = press.interpolate({ inputRange: [0, 1], outputRange: [1, 0.82] });
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: off, busy }}
      disabled={off}
      onPress={onPress}
      onPressIn={() => to(1)}
      onPressOut={() => to(0)}
    >
      <Animated.View
        style={[s.big, outline ? s.outline : null, { backgroundColor: off ? light.surfaceHigh : fill, opacity }]}
      >
        {busy ? (
          <ActivityIndicator color={ink} />
        ) : (
          <T variant="titleSmall" weight="700" color={off ? light.inkMuted : ink}>
            {label}
          </T>
        )}
      </Animated.View>
    </Pressable>
  );
}

/** A tab or pushed screen: glass header (solid unless glass is switched on), scrolling paper body. */
export function TeamScreen({
  title,
  left,
  children,
  onRefresh,
  refreshing = false,
}: {
  title: string;
  left?: ReactNode;
  children: ReactNode;
  onRefresh?: () => void;
  refreshing?: boolean;
}) {
  return (
    <SafeAreaView style={s.screen} edges={['top', 'left', 'right']}>
      <GlassHeader style={s.header}>
        {left}
        <T variant="title" accessibilityRole="header">
          {title}
        </T>
      </GlassHeader>
      <ScrollView
        contentContainerStyle={s.body}
        keyboardShouldPersistTaps="handled"
        refreshControl={onRefresh ? <RefreshControl refreshing={refreshing} onRefresh={onRefresh} /> : undefined}
      >
        {children}
      </ScrollView>
    </SafeAreaView>
  );
}

/** Content stays paper (plan §11): an opaque card. */
export function Card({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return <View style={[s.card, style]}>{children}</View>;
}

const SKELETON_ROWS = [28, 20, 20] as const;
const SKELETON_LOOP_MS = 1200;

/**
 * First load (design spec §9.1 #3): a card-sized placeholder that fades in only after 200 ms (fast loads show
 * nothing) and breathes 0.55 to 0.85; under reduce motion it holds still. The content then fades in over its place.
 */
export function Busy() {
  const { reduceMotion } = useGlass();
  const [t] = useState(() => new Animated.Value(0));
  useEffect(() => {
    const show = Animated.timing(t, {
      toValue: 0.85,
      duration: fieldMs(duration.short, reduceMotion),
      delay: indicator.showAfter,
      easing: bezier(easing.enter),
      useNativeDriver: true,
    });
    const breathe = Animated.loop(
      Animated.sequence(
        [0.55, 0.85].map((v) =>
          Animated.timing(t, {
            toValue: v,
            duration: SKELETON_LOOP_MS / 2,
            easing: bezier(easing.move),
            useNativeDriver: true,
          }),
        ),
      ),
    );
    const anim = reduceMotion ? show : Animated.sequence([show, breathe]);
    anim.start();
    return () => anim.stop();
  }, [t, reduceMotion]);
  return (
    <Animated.View style={[s.card, { opacity: t }]} accessibilityRole="progressbar" accessibilityState={{ busy: true }}>
      {SKELETON_ROWS.map((h, i) => (
        <View key={i} style={[s.bone, { height: h, width: i === 0 ? '60%' : '100%' }]} />
      ))}
    </Animated.View>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.canvas },
  header: {
    minHeight: 60,
    paddingHorizontal: space.gutter,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
  },
  body: { padding: space.gutter, gap: space.lg, paddingBottom: space.huge },
  card: {
    backgroundColor: light.surface,
    borderRadius: radii.card,
    borderCurve: 'continuous',
    borderWidth: StyleSheet.hairlineWidth,
    borderColor: light.line,
    padding: space.lg,
    gap: space.sm,
  },
  big: {
    minHeight: BIG_BUTTON,
    borderRadius: radii.tile,
    borderCurve: 'continuous',
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.xl,
  },
  outline: { minHeight: LEADER_TOUCH, borderWidth: 1, borderColor: light.line },
  bone: { backgroundColor: light.surfaceHigh, borderRadius: radii.tile },
});

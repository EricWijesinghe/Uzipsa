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
import { distance, duration, easing, GlassHeader, toneScale, useGlass } from '@uzipsa/ui/src/glass';

/** Text one step up from the shared scale: +2 pt, same line rhythm. */
export const FIELD_STEP = 2;
/** Primary buttons: a thumb in a work glove hits them without looking. */
export const BIG_BUTTON = 72;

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

/** The one filled button of a screen, 72 px tall; the press darkens smoothly instead of snapping. */
export function BigButton({
  label,
  onPress,
  disabled = false,
  busy = false,
}: {
  label: string;
  onPress: () => void;
  disabled?: boolean;
  busy?: boolean;
}) {
  const off = disabled || busy;
  const { fill, label: ink } = useFill();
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
      <Animated.View style={[s.big, { backgroundColor: off ? light.surfaceHigh : fill, opacity }]}>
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
  scrollEnabled = true,
}: {
  title: string;
  left?: ReactNode;
  children: ReactNode;
  onRefresh?: () => void;
  refreshing?: boolean;
  /** Off while a finger draws on the screen (the signature pad). */
  scrollEnabled?: boolean;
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
        scrollEnabled={scrollEnabled}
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

export function Busy() {
  return (
    <View style={s.busy}>
      <ActivityIndicator color={light.brand} />
    </View>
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
  busy: { paddingVertical: space.huge, alignItems: 'center' },
});

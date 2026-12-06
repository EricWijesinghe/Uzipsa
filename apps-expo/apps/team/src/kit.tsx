// Team app building blocks over the shared kit: text 2 pt larger and 72 px primary buttons for outdoor, gloved use,
// 56 pt targets everywhere else, solid surfaces by default, and motion that only ever fades and glides (design spec §9,
// tone `field`).
// shortcut: motion runs on React Native's Animated with the native driver, the one UI-thread animation this binary has;
// move to Reanimated and keyboard-controller when the design spec's R2 native release lands (the kit's CSS
// transitions are a no-op on native, so they would make every change here instant).
import { BottomTabBarHeightContext } from 'expo-router/js-tabs';
import { useContext, useEffect, useState, type ReactNode } from 'react';
import {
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
  TAB_BAR_SPACE,
  toneScale,
  useGlass,
  useGlassLook,
} from '@uzipsa/ui/src/glass';

/** Text one step up from the shared scale: +2 pt, and +4 on the line (spec §3.4 field scale). */
export const FIELD_STEP = 2;
export const FIELD_LINE_STEP = 4;
/** Primary buttons: a thumb in a work glove hits them without looking. */
export const BIG_BUTTON = 72;
/** Every other target for the team leader (spec §3.5 MIN_TOUCH_FIELD). */
export const MIN_TOUCH_FIELD = 56;
/**
 * Tab bar label colours. The bar is glass, where text is `ink` or `inkSoft` only (glass tokens): `inkMuted` labels
 * fell under AA over a dark backdrop. Inactive glyphs stay `inkMuted` (3:1 is enough for an icon).
 */
export const TAB_TINT = { active: light.ink, inactive: light.inkSoft, glyphOff: light.inkMuted } as const;

/** Size of a variant in the team app. */
export const fieldType = (v: Variant) => ({
  fontSize: type[v].fontSize + FIELD_STEP,
  lineHeight: type[v].lineHeight + FIELD_LINE_STEP,
});

export function T({ variant = 'body', style, ...rest }: TxtProps) {
  return <Txt variant={variant} style={[fieldType(variant), style]} {...rest} />;
}

/** Chips are drawn 44 tall and reach 56 with hitSlop (spec §11 L12). */
const CHIP_HEIGHT = 44;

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
        {/* Busy keeps the label in place (no spinner swap); the state is announced through accessibilityState. */}
        <T variant="titleSmall" weight="700" color={off ? light.inkMuted : ink}>
          {label}
        </T>
      </Animated.View>
    </Pressable>
  );
}

/** Opacity that eases toward `to` on the UI thread; the value the press and selection layers share. */
function useEased(to: number, ms: number) {
  const { reduceMotion } = useGlass();
  const [v] = useState(() => new Animated.Value(to));
  useEffect(() => {
    const anim = Animated.timing(v, {
      toValue: to,
      duration: fieldMs(ms, reduceMotion),
      easing: bezier(easing.move),
      useNativeDriver: true,
    });
    anim.start();
    return () => anim.stop();
  }, [v, to, ms, reduceMotion]);
  return v;
}

/** A 56 pt button: outlined (`plain` false) or text only; the press dims smoothly. */
export function SoftButton({
  label,
  onPress,
  disabled = false,
  plain = false,
}: {
  label: string;
  onPress: () => void;
  disabled?: boolean;
  plain?: boolean;
}) {
  const [pressed, setPressed] = useState(false);
  const opacity = useEased(pressed ? 0.7 : 1, duration.micro);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      onPressIn={() => setPressed(true)}
      onPressOut={() => setPressed(false)}
    >
      <Animated.View style={[plain ? s.plain : s.soft, { opacity }]}>
        <T variant="label" weight="600" color={disabled ? light.inkMuted : plain ? light.brand : light.ink}>
          {label}
        </T>
      </Animated.View>
    </Pressable>
  );
}

function Chip({ label, on, onPress }: { label: string; on: boolean; onPress: () => void }) {
  const fill = useEased(on ? 1 : 0, duration.short);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ selected: on }}
      onPress={onPress}
      hitSlop={(MIN_TOUCH_FIELD - CHIP_HEIGHT) / 2}
      style={s.chip}
    >
      <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, s.chipOn, { opacity: fill }]} />
      <T variant="label" weight="600" color={light.ink}>
        {label}
      </T>
    </Pressable>
  );
}

/** One-of-several choice: 44 pt chips reaching 56 pt with hitSlop; the selected fill fades across. */
export function Chips<K extends string>({
  options,
  value,
  onChange,
}: {
  options: readonly { key: K; label: string }[];
  value: K;
  onChange: (key: K) => void;
}) {
  return (
    <View style={s.chips}>
      {options.map((o) => (
        <Chip key={o.key} label={o.label} on={o.key === value} onPress={() => onChange(o.key)} />
      ))}
    </View>
  );
}

/**
 * A tab or pushed screen: the glass header floats over the body, which scrolls on under it (the glass shows the page
 * through it), over the page backdrop; tab pages end above the floating tab bar.
 */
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
  // Tab screens end above the floating tab bar (the context is undefined on a pushed screen, outside the tabs).
  const inTabs = useContext(BottomTabBarHeightContext) !== undefined;
  const look = useGlassLook();
  const [head, setHead] = useState(HEADER_MIN);
  return (
    <SafeAreaView style={[s.screen, look.page]} edges={['top', 'left', 'right']}>
      {/* Its own box: the header sits at the top of the safe area, not under the status bar. */}
      <View style={s.grow}>
        <ScrollView
          contentContainerStyle={[
            s.body,
            { paddingTop: head + space.gutter, paddingBottom: (inTabs ? TAB_BAR_SPACE : 0) + space.huge },
          ]}
          scrollIndicatorInsets={{ top: head }}
          scrollEnabled={scrollEnabled}
          keyboardShouldPersistTaps="handled"
          refreshControl={
            onRefresh ? (
              <RefreshControl refreshing={refreshing} onRefresh={onRefresh} progressViewOffset={head} />
            ) : undefined
          }
        >
          {children}
        </ScrollView>
        <View style={s.headerDock} onLayout={(e) => setHead(e.nativeEvent.layout.height)}>
          <GlassHeader style={s.header}>
            {left}
            <T variant="title" accessibilityRole="header" numberOfLines={1} style={s.grow}>
              {title}
            </T>
          </GlassHeader>
        </View>
      </View>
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

const HEADER_MIN = 60;

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.canvas },
  headerDock: { position: 'absolute', top: 0, left: 0, right: 0 },
  grow: { flex: 1 },
  header: {
    minHeight: HEADER_MIN,
    paddingHorizontal: space.gutter,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
  },
  body: { padding: space.gutter, gap: space.lg },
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
  soft: {
    minHeight: MIN_TOUCH_FIELD,
    borderRadius: radii.pill,
    borderWidth: StyleSheet.hairlineWidth * 2,
    borderColor: light.line,
    backgroundColor: light.surface,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.xl,
  },
  plain: { minHeight: MIN_TOUCH_FIELD, alignItems: 'center', justifyContent: 'center', paddingHorizontal: space.md },
  chips: { flexDirection: 'row', flexWrap: 'wrap', gap: space.md, paddingVertical: space.sm },
  chip: {
    minHeight: CHIP_HEIGHT,
    justifyContent: 'center',
    borderRadius: radii.pill,
    borderWidth: StyleSheet.hairlineWidth * 2,
    borderColor: light.line,
    paddingHorizontal: space.lg,
    backgroundColor: light.surface,
    overflow: 'hidden',
  },
  chipOn: { backgroundColor: light.primaryTint },
  outline: { minHeight: MIN_TOUCH_FIELD, borderWidth: 1, borderColor: light.line },
  bone: { backgroundColor: light.surfaceHigh, borderRadius: radii.tile },
});

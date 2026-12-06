// Liquid glass inputs: search field, select, switch, tabs and toast. Moving parts spring on transform and opacity
// only (UI thread on native, compositor on the web); reduce motion makes them jump or crossfade.
import { useState, type ReactNode } from 'react';
import {
  Animated,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  TextInput,
  View,
  type LayoutChangeEvent,
  type TextInputProps,
  type ViewStyle,
} from 'react-native';

import { useFill } from '../fill';
import { Txt } from '../text';
import { light, MIN_TOUCH, radii, readableOn, space } from '../tokens';
import { alpha, toneColor, type LiquidTone } from './liquid';
import { bounce, bounceCss, distance, useSpringTo } from './motion';
import { GlassIconButton, LiquidBody, useHover } from './pill';
import { phaseOpacity, usePresence, type Phase } from './presence';
import { useGlass } from './state';

/** A search field on clear glass with a trailing action (add, filter) in its own glass segment. */
export function GlassSearch({
  leading,
  actionLabel,
  onAction,
  action,
  ...input
}: TextInputProps & { leading?: ReactNode; actionLabel?: string; onAction?: () => void; action?: ReactNode }) {
  return (
    <LiquidBody style={s.field}>
      {leading}
      <TextInput
        placeholderTextColor={light.inkMuted}
        {...input}
        style={[s.input, Platform.OS === 'web' ? s.inputWeb : null]}
      />
      {onAction && actionLabel ? (
        <GlassIconButton accessibilityLabel={actionLabel} onPress={onAction}>
          {action}
        </GlassIconButton>
      ) : null}
    </LiquidBody>
  );
}

/** A choice on clear glass with a check box at its end, green when chosen. */
export function GlassSelect({
  label,
  checked,
  onChange,
  leading,
}: {
  label: string;
  checked: boolean;
  onChange: (on: boolean) => void;
  leading?: ReactNode;
}) {
  const hover = useHover();
  const { reduceMotion } = useGlass();
  const tick = useSpringTo(checked ? 1 : 0, reduceMotion);
  return (
    <Pressable
      accessibilityRole="checkbox"
      accessibilityLabel={label}
      accessibilityState={{ checked }}
      onPress={() => onChange(!checked)}
      onHoverIn={hover.onHoverIn}
      onHoverOut={hover.onHoverOut}
    >
      {({ pressed }) => (
        <LiquidBody pressed={pressed} hovered={hover.hovered} style={s.field}>
          {leading}
          <Txt style={s.grow}>{label}</Txt>
          <View style={s.box}>
            <Animated.View
              style={[
                s.boxOn,
                { opacity: tick, transform: [{ scale: tick }] },
                bounceCss(['opacity', 'transform'], reduceMotion),
              ]}
            >
              <Txt variant="label" weight="700" color={readableOn(toneColor('success'))}>
                ✓
              </Txt>
            </Animated.View>
          </View>
        </LiquidBody>
      )}
    </Pressable>
  );
}

const TRACK_W = 56;
const TRACK_H = 32;
const KNOB = 26;
const KNOB_GAP = (TRACK_H - KNOB) / 2;
const KNOB_TRAVEL = TRACK_W - KNOB - KNOB_GAP * 2;

/**
 * A switch: its coloured, glowing glass (green unless a tone is given) fades in under a glass knob that springs
 * across. Primary follows the fill in use.
 */
export function GlassToggle({
  value,
  onValueChange,
  accessibilityLabel,
  disabled = false,
  tone = 'success',
}: {
  value: boolean;
  onValueChange: (on: boolean) => void;
  accessibilityLabel: string;
  disabled?: boolean;
  tone?: Exclude<LiquidTone, 'clear'>;
}) {
  const { reduceMotion } = useGlass();
  const x = useSpringTo(value ? KNOB_TRAVEL : 0, reduceMotion);
  const on = useSpringTo(value ? 1 : 0, reduceMotion);
  return (
    <Pressable
      accessibilityRole="switch"
      accessibilityLabel={accessibilityLabel}
      accessibilityState={{ checked: value, disabled }}
      disabled={disabled}
      onPress={() => onValueChange(!value)}
      style={[s.toggleHit, disabled ? s.faded : null]}
    >
      <LiquidBody style={s.track}>
        <Animated.View
          pointerEvents="none"
          style={[StyleSheet.absoluteFill, { opacity: on }, bounceCss(['opacity'], reduceMotion)]}
        >
          <LiquidBody tone={tone} style={s.fill} />
        </Animated.View>
        <Animated.View style={[s.knob, { transform: [{ translateX: x }] }, bounceCss(['transform'], reduceMotion)]} />
      </LiquidBody>
    </Pressable>
  );
}

/**
 * Tabs on one glass pill; the chosen tab's glass, faintly tinted and lit from inside, slides under the labels. Each tab
 * is as wide as its label at least (one line, never a syllable per line); with more tabs than fit, the row scrolls.
 */
export function GlassTabs<K extends string>({
  tabs,
  value,
  onChange,
}: {
  tabs: readonly { key: K; label: string }[];
  value: K;
  onChange: (key: K) => void;
}) {
  const { reduceMotion } = useGlass();
  const { fill } = useFill();
  const [cells, setCells] = useState<Record<number, { x: number; w: number }>>({});
  const at = Math.max(
    0,
    tabs.findIndex((t) => t.key === value),
  );
  const cur = cells[at];
  const x = useSpringTo(cur?.x ?? 0, reduceMotion);
  const measure = (i: number) => (e: LayoutChangeEvent) => {
    const { x: left, width } = e.nativeEvent.layout;
    setCells((c) => (c[i]?.x === left && c[i]?.w === width ? c : { ...c, [i]: { x: left, w: width } }));
  };
  return (
    <LiquidBody style={s.tabs}>
      <ScrollView
        horizontal
        showsHorizontalScrollIndicator={false}
        contentContainerStyle={s.tabRow}
        accessibilityRole="tablist"
      >
        {cur ? (
          <Animated.View
            pointerEvents="none"
            style={[
              s.indicator,
              { width: cur.w },
              { transform: [{ translateX: x }] },
              bounceCss(['transform', 'width'], reduceMotion),
            ]}
          >
            <LiquidBody style={[s.fill, { backgroundColor: alpha(fill, CHOSEN_TINT) }]}>
              <View
                pointerEvents="none"
                style={[StyleSheet.absoluteFill, s.chosenGlow, { boxShadow: chosenGlow(fill) }]}
              />
            </LiquidBody>
          </Animated.View>
        ) : null}
        {tabs.map((t, i) => {
          const on = t.key === value;
          return (
            <Pressable
              key={t.key}
              accessibilityRole="tab"
              accessibilityState={{ selected: on }}
              onPress={() => onChange(t.key)}
              onLayout={measure(i)}
              style={s.tab}
            >
              <Txt variant="body" weight={on ? '700' : '600'} color={on ? light.ink : light.inkSoft} numberOfLines={1}>
                {t.label}
              </Txt>
            </Pressable>
          );
        })}
      </ScrollView>
    </LiquidBody>
  );
}

/** α of the fill tint on the chosen tab's glass; the label on it stays ink. */
const CHOSEN_TINT = 0.1;
const chosenGlow = (fill: string) =>
  `inset 0 0 12px 1px ${alpha(fill, 0.28)}, inset 0 -6px 10px -6px ${alpha(fill, 0.35)}`;

const TOAST_EXIT_MS = Math.round(bounce.ms * 0.6);

/**
 * A toast on clear glass with a rim in its tone; it springs up and fades in, and fades down on its way out. The
 * message stays readable through the exit.
 */
export function GlassToast({ message, tone = 'warning' }: { message: string | null; tone?: LiquidTone }) {
  const { mounted, phase } = usePresence(message !== null, TOAST_EXIT_MS);
  const [last, setLast] = useState(message);
  if (message !== null && message !== last) setLast(message);
  return mounted ? <ToastBody text={message ?? last ?? ''} phase={phase} tone={tone} /> : null;
}

// Mounted per showing, so its springs start from the entering values.
function ToastBody({ text, phase, tone }: { text: string; phase: Phase; tone: LiquidTone }) {
  const { reduceMotion } = useGlass();
  const y = useSpringTo(phase === 'shown' || reduceMotion ? 0 : distance.toast, reduceMotion);
  const fade = useSpringTo(phaseOpacity(phase), false);
  const { fill } = useFill();
  return (
    <Animated.View
      pointerEvents="none"
      accessibilityLiveRegion="polite"
      accessibilityRole="alert"
      style={[s.toast, { opacity: fade, transform: [{ translateY: y }] }, bounceCss(['opacity', 'transform'], false)]}
    >
      <LiquidBody glow={tone} style={[s.toastBody, { borderColor: toneColor(tone, fill) }]}>
        <Txt variant="body" color={light.ink}>
          {text}
        </Txt>
      </LiquidBody>
    </Animated.View>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1 },
  faded: { opacity: 0.5 },
  fill: { flex: 1 },
  field: {
    minHeight: 60,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingLeft: space.xl,
    paddingRight: space.xs,
  },
  input: { flex: 1, minHeight: MIN_TOUCH, fontSize: 16, color: light.ink },
  inputWeb: { outlineStyle: 'none' } as object,
  box: {
    width: MIN_TOUCH,
    height: MIN_TOUCH,
    borderRadius: radii.chip,
    margin: space.xs,
    backgroundColor: 'rgba(23,35,44,0.06)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  boxOn: {
    width: 30,
    height: 30,
    borderRadius: 8,
    backgroundColor: toneColor('success'),
    alignItems: 'center',
    justifyContent: 'center',
  },
  toggleHit: { minWidth: MIN_TOUCH, minHeight: MIN_TOUCH, justifyContent: 'center' },
  track: { width: TRACK_W, height: TRACK_H },
  knob: {
    position: 'absolute',
    top: KNOB_GAP,
    left: KNOB_GAP,
    width: KNOB,
    height: KNOB,
    borderRadius: KNOB / 2,
    backgroundColor: light.surface,
    // A glass bead: lit from the top left, a white rim, a shade along its bottom.
    backgroundImage:
      'radial-gradient(circle at 35% 25%, #FFFFFF 0%, rgba(255,255,255,0.95) 35%, rgba(222,230,240,0.95) 100%)',
    boxShadow:
      '0 2px 6px rgba(23,35,44,0.25), 0 6px 12px -6px rgba(23,35,44,0.25), inset 0 0 0 1.5px rgba(255,255,255,0.95), ' +
      'inset 0 -3px 4px rgba(96,118,148,0.18), inset 0 1.5px 0 #FFFFFF',
  } as ViewStyle,
  tabs: { padding: space.xs, alignSelf: 'stretch' },
  tabRow: { flexDirection: 'row', flexGrow: 1 },
  indicator: { position: 'absolute', top: 0, bottom: 0, left: 0 },
  chosenGlow: { borderRadius: radii.pill },
  tab: {
    flexGrow: 1,
    minHeight: MIN_TOUCH,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.md,
  },
  toast: { position: 'absolute', left: space.gutter, right: space.gutter, bottom: space.huge, alignItems: 'center' },
  toastBody: { borderWidth: 1.5, paddingHorizontal: space.xl, paddingVertical: space.md, maxWidth: 560 },
});

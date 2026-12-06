// Liquid glass controls: the body every pill, card and field is drawn on, the buttons, and the card. No native glass
// import here (the customer app bundles this file): Liquid Glass comes in through the provider's `native` view.
import { useContext, useState, type ReactNode } from 'react';
import {
  ActivityIndicator,
  Animated,
  Pressable,
  StyleSheet,
  View,
  type LayoutChangeEvent,
  type StyleProp,
  type ViewStyle,
} from 'react-native';

import { useFill } from '../fill';
import { Txt } from '../text';
import { light, MIN_TOUCH, radii, readableOn, space } from '../tokens';
import { DISPERSION_RING, liquidLook, surfaceLight, toneColor, type LiquidTone } from './liquid';
import { bounceCss, duration, easing, pressScale, transition, useSpringTo } from './motion';
import { Nested, useGlass } from './state';
import { pageBackdrop } from './tokens';

/** How far the press dims the highlight: the light shifts as the glass is pushed in. */
const PRESSED_SHEEN = 0.55;
const HOVER_LIFT = -2;

/**
 * The glass a liquid control is made of. `pressed` scales it down and dims its highlight, `hovered` lifts it (web
 * pointer); both spring back. Children sit between the highlight and the rim light.
 */
export function LiquidBody({
  tone = 'clear',
  glow,
  radius = radii.pill,
  pressed = false,
  hovered = false,
  scaleTo = pressScale.button,
  card = false,
  style,
  children,
}: {
  tone?: LiquidTone;
  /** The colour a clear body glows. */
  glow?: LiquidTone;
  radius?: number;
  pressed?: boolean;
  hovered?: boolean;
  scaleTo?: number;
  /** Text may sit anywhere on it (cards, popovers): no see-through edges. */
  card?: boolean;
  style?: StyleProp<ViewStyle>;
  children?: ReactNode;
}) {
  const { tier, reduceMotion, native: NativeGlass } = useGlass();
  const nested = useContext(Nested);
  const { fill } = useFill();
  const look = liquidLook(tier, tone, { fill, nested, glow, card });
  const still = reduceMotion;
  const scale = useSpringTo(pressed && !still ? scaleTo : 1, still);
  const lift = useSpringTo(hovered && !pressed && !still ? HOVER_LIFT : 0, still);
  const sheen = useSpringTo(pressed ? PRESSED_SHEEN : 1, still);
  const round: ViewStyle = { borderRadius: radius, borderCurve: 'continuous' };
  const liquid = tier === 'G1' && tone === 'clear' && !nested && NativeGlass;
  return (
    <Animated.View
      style={[
        round,
        look.body,
        liquid ? s.clearBody : null,
        style,
        { transform: [{ translateY: lift }, { scale }] },
        bounceCss(['transform'], still),
      ]}
    >
      {liquid ? (
        <NativeGlass
          glassEffectStyle="clear"
          tintColor={String(look.body.backgroundColor)}
          colorScheme="light"
          style={[StyleSheet.absoluteFill, round]}
        />
      ) : null}
      <Animated.View
        pointerEvents="none"
        style={[StyleSheet.absoluteFill, round, look.sheen, { opacity: sheen }, bounceCss(['opacity'], still)]}
      />
      <Nested.Provider value>{children}</Nested.Provider>
      <View pointerEvents="none" style={[StyleSheet.absoluteFill, round, look.rim]} />
      {tier === 'W' && tone === 'clear' ? (
        <View pointerEvents="none" style={[StyleSheet.absoluteFill, round, DISPERSION_RING]} />
      ) : null}
    </Animated.View>
  );
}

/** Pressed and hovered state of a pressable, for LiquidBody. */
export function useHover() {
  const [hovered, setHovered] = useState(false);
  return { hovered, onHoverIn: () => setHovered(true), onHoverOut: () => setHovered(false) };
}

export type GlassPillProps = {
  label: string;
  onPress: () => void;
  tone?: LiquidTone;
  disabled?: boolean;
  busy?: boolean;
  /** 44 high with the small label; otherwise 52 high. */
  compact?: boolean;
  /** As wide as its label instead of its column. */
  fit?: boolean;
  icon?: ReactNode;
  /** Screen-reader name when it differs from the label. */
  accessibilityLabel?: string;
};

/** A liquid button: clear glass (secondary) or a tinted body that glows its colour (primary, danger). */
export function GlassPill({
  label,
  onPress,
  tone = 'clear',
  disabled = false,
  busy = false,
  compact = false,
  fit = false,
  icon,
  accessibilityLabel,
}: GlassPillProps) {
  const off = disabled || busy;
  const { fill } = useFill();
  const look = off ? 'clear' : tone;
  const ink = look === 'clear' ? (off ? light.inkFaint : light.ink) : readableOn(toneColor(look, fill));
  const hover = useHover();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? label}
      accessibilityState={{ disabled: off, busy }}
      disabled={off}
      onPress={onPress}
      onHoverIn={hover.onHoverIn}
      onHoverOut={hover.onHoverOut}
      style={fit ? s.fit : null}
    >
      {({ pressed }) => (
        <LiquidBody
          tone={look}
          pressed={pressed}
          hovered={hover.hovered}
          style={[compact ? s.compact : s.full, disabled && !busy ? s.off : null]}
        >
          {busy ? <ActivityIndicator color={ink} /> : icon}
          {busy ? null : (
            <Txt variant={compact ? 'label' : 'titleSmall'} weight="700" color={ink} numberOfLines={2} style={s.label}>
              {label}
            </Txt>
          )}
        </LiquidBody>
      )}
    </Pressable>
  );
}

/** A square liquid button holding one glyph (power, close, add). */
export function GlassIconButton({
  accessibilityLabel,
  onPress,
  disabled = false,
  children,
}: {
  accessibilityLabel: string;
  onPress: () => void;
  disabled?: boolean;
  children: ReactNode;
}) {
  const hover = useHover();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      onHoverIn={hover.onHoverIn}
      onHoverOut={hover.onHoverOut}
    >
      {({ pressed }) => (
        <LiquidBody
          radius={radii.tile}
          pressed={pressed}
          hovered={hover.hovered}
          scaleTo={pressScale.icon}
          style={s.icon}
        >
          {children}
        </LiquidBody>
      )}
    </Pressable>
  );
}

const SHIMMER = 'linear-gradient(105deg, rgba(255,255,255,0) 0%, rgba(255,255,255,0.6) 50%, rgba(255,255,255,0) 100%)';
const SHIMMER_WIDTH = 0.45;

/**
 * A liquid card. A light sweeps across it when it gains focus or the pointer (not under reduce motion); `onPress`
 * makes it a button.
 */
export function GlassPanel({
  onPress,
  accessibilityLabel,
  style,
  children,
}: {
  onPress?: () => void;
  accessibilityLabel?: string;
  style?: StyleProp<ViewStyle>;
  children: ReactNode;
}) {
  const { reduceMotion } = useGlass();
  const [lit, setLit] = useState(false);
  const [width, setWidth] = useState(0);
  const x = useSpringTo(lit ? width : -width * SHIMMER_WIDTH * 2, reduceMotion);
  const on = () => setLit(true);
  const off = () => setLit(false);
  return (
    <Pressable
      onPress={onPress}
      disabled={!onPress}
      accessible={!!onPress}
      accessibilityRole={onPress ? 'button' : undefined}
      accessibilityLabel={accessibilityLabel}
      onHoverIn={on}
      onHoverOut={off}
      onFocus={on}
      onBlur={off}
      onLayout={(e: LayoutChangeEvent) => setWidth(e.nativeEvent.layout.width)}
    >
      {({ pressed }) => (
        <LiquidBody
          radius={radii.card}
          card
          pressed={pressed && !!onPress}
          scaleTo={pressScale.card}
          style={[s.panel, style]}
        >
          {reduceMotion || width === 0 ? null : (
            // Clipped on its own layer, so the card's content (menus, focus rings) is never cut off.
            <View pointerEvents="none" style={[StyleSheet.absoluteFill, s.sweepClip]}>
              <Animated.View
                style={[
                  s.shimmer,
                  { transform: [{ translateX: x }] },
                  transition(['transform'], duration.sweep, easing.move),
                ]}
              />
            </View>
          )}
          {children}
        </LiquidBody>
      )}
    </Pressable>
  );
}

const s = StyleSheet.create({
  clearBody: { backgroundColor: 'transparent' },
  full: {
    minHeight: 52,
    flexDirection: 'row',
    gap: space.sm,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.xl,
    paddingVertical: space.sm,
  },
  fit: { alignSelf: 'flex-start' },
  // Disabled reads as resting, not as a broken enabled button.
  off: { opacity: 0.5 },
  label: { textAlign: 'center', flexShrink: 1 },
  compact: {
    minHeight: MIN_TOUCH,
    flexDirection: 'row',
    gap: space.xs,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.xl,
    paddingVertical: space.xs,
  },
  icon: { width: 52, height: 52, alignItems: 'center', justifyContent: 'center' },
  panel: { padding: space.lg, gap: space.sm },
  sweepClip: { overflow: 'hidden', borderRadius: radii.card, borderCurve: 'continuous' },
  shimmer: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    width: `${SHIMMER_WIDTH * 100}%`,
    backgroundImage: SHIMMER,
  } as ViewStyle,
});

/**
 * Static glass looks for plain Views a screen already lays out (cards, banners, a segmented switch, the page under
 * them). Tier S returns empty styles, so the flat design look stays as it is.
 */
export function useGlassLook(): { page: ViewStyle; card: ViewStyle; track: ViewStyle } {
  const { tier } = useGlass();
  const { fill } = useFill();
  if (tier === 'S') return { page: {}, card: {}, track: {} };
  const card = liquidLook(tier, 'clear', { fill, card: true }).body;
  return {
    page: pageBackdrop(tier),
    card: { ...card, borderColor: 'rgba(255,255,255,0.8)' },
    track: { backgroundColor: 'rgba(255,255,255,0.45)', boxShadow: surfaceLight.inner } as ViewStyle,
  };
}

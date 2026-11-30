// Bars and small pieces on glass. Same geometry as the opaque chrome they replace: only fill, edge and time change.
import { useState, type ReactNode } from 'react';
import { Pressable, StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';

import { light, MIN_TOUCH, radii } from '../tokens';
import { duration, transition } from './motion';
import { GlassSurface, type GlassEdge } from './surface';
import { elevation } from './tokens';

/** Top bar: `bar` glass with its hairline toward the content. */
export function GlassHeader({ style, children }: { style?: StyleProp<ViewStyle>; children: ReactNode }) {
  return (
    <GlassSurface material="bar" edge="bottom" accessibilityRole="toolbar" style={style}>
      {children}
    </GlassSurface>
  );
}

/** Tab bar or console side rail: `bar` glass; `edge` is the side facing the content. */
export function GlassTabBar({
  edge = 'top',
  style,
  children,
}: {
  edge?: GlassEdge;
  style?: StyleProp<ViewStyle>;
  children?: ReactNode;
}) {
  return (
    <GlassSurface material="bar" edge={edge} style={style}>
      {children}
    </GlassSurface>
  );
}

/** Content stays paper: `solid` is an opaque card (e1); `glass` is for captions over imagery only. */
export function GlassCard({
  variant = 'solid',
  style,
  children,
}: {
  variant?: 'solid' | 'glass';
  style?: StyleProp<ViewStyle>;
  children: ReactNode;
}) {
  if (variant === 'glass') {
    return (
      <GlassSurface material="thin" style={[s.card, style]}>
        {children}
      </GlassSurface>
    );
  }
  return <View style={[s.card, s.solidCard, style]}>{children}</View>;
}

/** Icon button on a glass bar: hover and press tint fade in and out instead of snapping. Never a filled button. */
export function GlassButton({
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
  const [hovered, setHovered] = useState(false);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      onHoverIn={() => setHovered(true)}
      onHoverOut={() => setHovered(false)}
      style={({ pressed }) => [s.button, pressed || hovered ? s.buttonOn : null, FADE]}
    >
      {children}
    </Pressable>
  );
}

const FADE = transition(['background-color'], duration.micro);

const s = StyleSheet.create({
  card: { borderRadius: radii.card, borderCurve: 'continuous', overflow: 'hidden' },
  solidCard: { backgroundColor: light.surface, boxShadow: elevation.e1 },
  button: {
    width: MIN_TOUCH,
    height: MIN_TOUCH,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: radii.chip,
    backgroundColor: 'rgba(23,35,44,0)',
  },
  buttonOn: { backgroundColor: 'rgba(23,35,44,0.06)' },
});

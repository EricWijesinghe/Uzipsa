import { useContext, type ReactNode } from 'react';
import { View, type ViewProps, type ViewStyle } from 'react-native';

import { surfaceLight } from './liquid';
import { blurKit, glassKit } from './native';
import { Nested, useGlass } from './state';
import type { GlassTier } from './tier';
import {
  elevation as shadows,
  glassBlur,
  glassEdge,
  specular,
  tintColor,
  type Elevation,
  type GlassMaterial,
} from './tokens';

export type GlassEdge = 'top' | 'bottom' | 'left' | 'right' | 'none';

const EDGE_WIDTH = 1;

/** The look of a surface; `tier` null = nested inside another surface (edges only). */
export function surfaceStyle(
  material: GlassMaterial,
  tier: GlassTier | null,
  edge: GlassEdge,
  highContrast: boolean,
  lift?: Elevation,
): ViewStyle {
  const line = highContrast ? glassEdge.contrast : glassEdge.hairline;
  const side = { top: 'Top', bottom: 'Bottom', left: 'Left', right: 'Right', none: null }[edge];
  const edges: ViewStyle =
    side && tier !== 'G1' ? { [`border${side}Width`]: EDGE_WIDTH, [`border${side}Color`]: line } : {};
  if (tier === null) return edges;
  const lit = tier === 'G2' || tier === 'W' || tier === 'G3';
  // Lit tiers draw the liquid inner light; floating surfaces (e3, e4) add the rainbow fringe at their rim.
  const floating = lift === 'e3' || lift === 'e4';
  const boxShadow = [
    lift ? shadows[lift] : null,
    lit && floating ? surfaceLight.disperse : null,
    lit ? surfaceLight.inner : null,
  ]
    .filter(Boolean)
    .join(', ');
  return {
    ...edges,
    ...(tier === 'G1' ? null : { backgroundColor: tintColor(material, tier) }),
    ...(boxShadow ? { boxShadow } : null),
    ...(lit ? { backgroundImage: specular } : null),
    // react-native-web passes backdrop-filter through (and adds the -webkit- prefix).
    ...(tier === 'W' ? ({ backdropFilter: glassBlur[material] } as ViewStyle) : null),
  };
}

/**
 * Live blur under the tint on iOS before Liquid Glass (G2): bars, sheets and dialogs only, never `thin` (captions,
 * list cards), so a long list never blurs. Android keeps the static frosted tint (G3): its blur costs frames.
 */
export const blurs = (tier: GlassTier | null, material: GlassMaterial) => tier === 'G2' && material !== 'thin';
const BLUR_INTENSITY: Record<GlassMaterial, number> = { bar: 40, sheet: 50, dialog: 60, thin: 0 };

export type GlassSurfaceProps = ViewProps & {
  material: GlassMaterial;
  /** Where the hairline goes, toward the content. */
  edge?: GlassEdge;
  elevation?: Elevation;
  children?: ReactNode;
};

/**
 * The material: Liquid Glass on iOS 26, live blur + tint on older iOS, backdrop-filter on the web, tint + highlight on
 * Android, opaque on tier S.
 */
export function GlassSurface({ material, edge = 'none', elevation, style, children, ...rest }: GlassSurfaceProps) {
  const { tier, highContrast } = useGlass();
  const nested = useContext(Nested);
  const look = surfaceStyle(material, nested ? null : tier, edge, highContrast, elevation);
  const body = <Nested.Provider value>{children}</Nested.Provider>;
  const GlassView = !nested && tier === 'G1' ? glassKit()?.GlassView : undefined;
  const BlurView = !nested && blurs(tier, material) ? blurKit()?.BlurView : undefined;
  if (GlassView) {
    return (
      <GlassView
        glassEffectStyle={material === 'thin' ? 'clear' : 'regular'}
        tintColor={tintColor(material, tier)}
        colorScheme="light"
        style={[look, style]}
        {...rest}
      >
        {body}
      </GlassView>
    );
  }
  if (BlurView) {
    return (
      <BlurView
        intensity={BLUR_INTENSITY[material]}
        tint="light"
        style={[look, style, { overflow: 'hidden' }]}
        {...rest}
      >
        {body}
      </BlurView>
    );
  }
  return (
    <View style={[look, style]} {...rest}>
      {body}
    </View>
  );
}

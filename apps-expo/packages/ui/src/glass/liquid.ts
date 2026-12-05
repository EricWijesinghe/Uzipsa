// The liquid look of a glass control (owner request 2026-12-05, reference board): a thick frosted body, a bright
// specular edge at the top and a softer one at the bottom, a thin bright rim with a faint rainbow fringe, layered
// depth, and a coloured glow under tinted controls. Box shadows and gradients only, so the web, iOS and Android draw
// the same layers; only the blur differs by tier. Tier S draws none of it.
import type { ViewStyle } from 'react-native';

import { light } from '../tokens';
import type { GlassTier } from './tier';
import { glassBlur, tintColor } from './tokens';

export type LiquidTone = 'clear' | 'primary' | 'success' | 'warning' | 'danger';

/** Success green and warning amber of the liquid controls; primary is the fill in use (owner colour or #2F6BE3). */
export const liquidHue = { success: '#12946C', warning: '#E39A2D' } as const;

/** `#RRGGBB` at `a` as rgba(). */
export function alpha(hex: string, a: number): string {
  const n = parseInt(hex.slice(1), 16);
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
}

// Inner light: the bright top edge, the glow under it, the softer bottom light, the bright rim, the rainbow fringe.
const INNER_CLEAR = [
  'inset 0 1px 0 rgba(255,255,255,0.95)',
  'inset 0 10px 14px -10px rgba(255,255,255,0.9)',
  'inset 0 -8px 12px -8px rgba(255,255,255,0.6)',
  'inset 0 0 0 1px rgba(255,255,255,0.55)',
  'inset 1px 1px 0 rgba(110,180,255,0.30)',
  'inset -1px -1px 0 rgba(255,160,110,0.30)',
].join(', ');
// Tinted bodies: the same light, plus a shade at the bottom that makes them read thick.
const INNER_TINT = [
  'inset 0 1px 0 rgba(255,255,255,0.75)',
  'inset 0 10px 14px -10px rgba(255,255,255,0.55)',
  'inset 0 -10px 16px -10px rgba(0,0,0,0.22)',
  'inset 0 0 0 1px rgba(255,255,255,0.22)',
].join(', ');

const DEPTH = [
  '0 0 0 0.5px rgba(23,35,44,0.10)',
  '0 1px 1px rgba(23,35,44,0.06)',
  '0 6px 14px -4px rgba(23,35,44,0.14)',
  '0 18px 36px -14px rgba(23,35,44,0.20)',
].join(', ');
// Chromatic dispersion: warm light bleeding out at the bottom right, cool at the top left.
const DISPERSE = '6px 8px 16px -10px rgba(255,150,80,0.45), -6px -4px 16px -10px rgba(80,160,255,0.40)';

const glow = (c: string) => `0 10px 24px -8px ${alpha(c, 0.55)}, 0 2px 6px -1px ${alpha(c, 0.3)}`;

// The sheen keeps the label band (38-62 %) clear, so text sits on the plain body colour and keeps its contrast.
const SHEEN_CLEAR =
  'linear-gradient(180deg, rgba(255,255,255,0.8) 0%, rgba(255,255,255,0.2) 38%, rgba(255,255,255,0) 62%, rgba(255,255,255,0.3) 100%)';
const SHEEN_TINT =
  'linear-gradient(180deg, rgba(255,255,255,0.4) 0%, rgba(255,255,255,0) 38%, rgba(0,0,0,0) 62%, rgba(0,0,0,0.12) 100%)';

/** The body colour of a tone: the fill in use for primary, white glass for clear. */
export function toneColor(tone: LiquidTone, fill: string = light.fill): string {
  if (tone === 'primary') return fill;
  if (tone === 'danger') return light.danger;
  if (tone === 'clear') return light.surface;
  return liquidHue[tone];
}

export type LiquidLook = { body: ViewStyle; sheen: ViewStyle; rim: ViewStyle };

/**
 * The three layers of a liquid control: `body` (fill, depth, glow, web blur), `sheen` (the highlight that shifts on
 * press) and `rim` (the inner light, drawn over the content). `nested`: inside another glass surface, so no blur;
 * `glow`: the colour a clear body glows.
 * Tier S returns empty layers: the caller keeps its solid look.
 */
export function liquidLook(
  tier: GlassTier,
  tone: LiquidTone,
  opts: { fill?: string; nested?: boolean; disperse?: boolean; glow?: LiquidTone } = {},
): LiquidLook {
  if (tier === 'S') return { body: {}, sheen: {}, rim: {} };
  const clear = tone === 'clear';
  // A tinted body glows its own colour; a clear one may glow another (the amber of a warning toast).
  const hue = clear ? opts.glow : tone;
  const outer = [
    DEPTH,
    hue && hue !== 'clear' ? glow(toneColor(hue, opts.fill)) : null,
    opts.disperse === false ? null : DISPERSE,
  ];
  const blur = clear && tier === 'W' && !opts.nested;
  return {
    body: {
      // G1 lets Liquid Glass draw a clear body; text still sits on its α >= 0.85 tint.
      backgroundColor: clear ? tintColor('thin', tier) : toneColor(tone, opts.fill),
      boxShadow: outer.filter(Boolean).join(', '),
      ...(blur ? ({ backdropFilter: glassBlur.thin } as ViewStyle) : null),
    },
    sheen: { backgroundImage: clear ? SHEEN_CLEAR : SHEEN_TINT },
    rim: { boxShadow: clear ? INNER_CLEAR : INNER_TINT },
  };
}

/** Floating surfaces (dialogs, sheets, the side rail) get the same inner light and dispersion as the controls. */
export const surfaceLight = { inner: INNER_CLEAR, disperse: DISPERSE } as const;

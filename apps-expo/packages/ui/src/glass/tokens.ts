// Glass materials, light theme only (owner decision 2026-11-30). Text on glass is `ink` or `inkSoft`, and on the
// dialog material also `inkMuted` (hints) and `danger` (errors); `brand` text stays on opaque surfaces. Every tint
// keeps α >= 0.85 (plan §11), so text keeps AA even over a black photo with no credit for blur. glass.test.ts fails
// if a tint drops or a text colour is added.
import type { ViewStyle } from 'react-native';

import { light } from '../tokens';
import type { GlassTier } from './tier';

export type GlassMaterial = 'bar' | 'sheet' | 'dialog' | 'thin';

/** Lowest tint α a glass surface may have: every material carries text. */
export const TEXT_ALPHA_FLOOR = 0.85;
/** The only text colours allowed on glass. */
export const GLASS_TEXT = [light.ink, light.inkSoft] as const;
/** Dialogs hold forms: hints and errors too, which is why the dialog tint is the densest. */
export const DIALOG_TEXT = [...GLASS_TEXT, light.inkMuted, light.danger] as const;

// α of the white tint per material and tier. G2 (iOS 15-25) has no live blur until expo-blur ships with a native
// release, so it takes the fake-glass (G3) values.
export const glassAlpha: Record<GlassMaterial, Record<GlassTier, number>> = {
  bar: { G1: 0.85, W: 0.85, G2: 0.9, G3: 0.9, G3lite: 0.94, S: 1 },
  sheet: { G1: 0.86, W: 0.86, G2: 0.96, G3: 0.96, G3lite: 0.98, S: 1 },
  dialog: { G1: 0.95, W: 0.95, G2: 0.97, G3: 0.97, G3lite: 1, S: 1 },
  thin: { G1: 0.85, W: 0.85, G2: 0.88, G3: 0.88, G3lite: 0.94, S: 1 },
};

/** Web `backdrop-filter` per material (tier W only). */
export const glassBlur: Record<GlassMaterial, string> = {
  bar: 'blur(24px) saturate(180%)',
  sheet: 'blur(32px) saturate(180%)',
  dialog: 'blur(32px) saturate(160%)',
  thin: 'blur(18px) saturate(160%)',
};

export const glassEdge = {
  hairline: 'rgba(23,35,44,0.10)',
  /** Increased contrast: a full-strength line. */
  contrast: light.inkSoft,
};

/** Top highlight over the tint and a softer one at the bottom (not on G1, G3-lite or S). */
export const specular =
  'linear-gradient(180deg, rgba(255,255,255,0.55) 0%, rgba(255,255,255,0) 40%, rgba(255,255,255,0) 82%, rgba(255,255,255,0.25) 100%)';

export const elevation = {
  e1: '0 1px 2px rgba(23,35,44,0.04), 0 2px 8px rgba(23,35,44,0.04)',
  e2: '0 8px 24px rgba(23,35,44,0.10)',
  e3: '0 -8px 32px rgba(23,35,44,0.12)',
  e4: '0 16px 48px rgba(23,35,44,0.18)',
} as const;
export type Elevation = keyof typeof elevation;

/**
 * The page under console glass (owner reference board): a soft cool grey-blue with a lighter middle and a faint
 * vignette, so the glass has something to show over. Its darkest stop keeps inkMuted page text at AA (tokens test).
 */
export const PAGE_BACKDROP_STOPS = ['#F3F6FA', '#E9EEF5', '#E3E9F1'] as const;
const PAGE_BACKDROP =
  `radial-gradient(120% 90% at 50% 30%, ${PAGE_BACKDROP_STOPS[0]} 0%, ${PAGE_BACKDROP_STOPS[1]} 55%, ${PAGE_BACKDROP_STOPS[2]} 100%), ` +
  'radial-gradient(40% 50% at 8% 0%, rgba(150,180,230,0.25), rgba(150,180,230,0) 100%)';

/** The page backdrop for a tier: the cool gradient while glass shows, nothing (the plain canvas) on tier S. */
export const pageBackdrop = (tier: GlassTier): ViewStyle =>
  tier === 'S' ? {} : ({ backgroundColor: PAGE_BACKDROP_STOPS[1], backgroundImage: PAGE_BACKDROP } as ViewStyle);

/** Behind sheets and dialogs: lighter where the platform blurs. */
export const scrimColor = (tier: GlassTier) =>
  tier === 'G1' || tier === 'W' ? 'rgba(23,35,44,0.32)' : 'rgba(23,35,44,0.40)';

/** The white tint of a material on a tier; tier S is the opaque surface. */
export function tintColor(material: GlassMaterial, tier: GlassTier): string {
  const a = glassAlpha[material][tier];
  return a >= 1 ? light.surface : `rgba(255,255,255,${a})`;
}

function rgb(hex: string): [number, number, number] {
  const m = /^#([0-9a-f]{6})$/i.exec(hex);
  if (!m?.[1]) throw new Error(`not a #RRGGBB colour: ${hex}`);
  const n = parseInt(m[1], 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

/** `#RRGGBB` of `tint` at `alpha` over `backdrop`: the colour text sits on, with no credit for blur. */
export function composite(alpha: number, backdrop: string, tint = '#FFFFFF'): string {
  const top = rgb(tint);
  const under = rgb(backdrop);
  const mix = top.map((c, i) => Math.round(c * alpha + (under[i] as number) * (1 - alpha)));
  return `#${mix.map((c) => c.toString(16).padStart(2, '0')).join('')}`;
}

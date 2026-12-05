// The liquid look of a glass control (owner request 2026-12-05, reference board): a thick frosted body, a bright
// specular edge at the top and a softer one at the bottom, a crisp white rim that splits into rainbow only at its curves, layered
// depth, and a coloured glow under tinted controls. Box shadows and gradients only, so the web, iOS and Android draw
// the same layers; only the blur differs by tier. Tier S draws none of it.
import type { ViewStyle } from 'react-native';

import { light } from '../tokens';
import type { GlassTier } from './tier';

export type LiquidTone = 'clear' | 'primary' | 'success' | 'warning' | 'danger';

/** Success green and warning amber of the liquid controls; primary is the fill in use (owner colour or #2F6BE3). */
export const liquidHue = { success: '#12946C', warning: '#E39A2D' } as const;

/** `#RRGGBB` at `a` as rgba(). */
export function alpha(hex: string, a: number): string {
  const n = parseInt(hex.slice(1), 16);
  return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
}

// Inner light, drawn over the content: a bright top edge and the glow under it, a bright lip at the bottom with a
// shade above it (the glass reads thick), a 1.75 px white rim with a grey-blue line inside it (the cut edge), and
// the sides bending the backdrop darker.
const INNER_CLEAR = [
  'inset 0 1.5px 0 rgba(255,255,255,1)',
  'inset 0 10px 14px -10px rgba(255,255,255,0.95)',
  'inset 0 -2.5px 1.5px -1px rgba(255,255,255,0.95)',
  'inset 0 -12px 14px -12px rgba(96,118,148,0.35)',
  'inset 0 0 0 1.75px rgba(255,255,255,0.95)',
  'inset 0 0 0 2.75px rgba(120,140,168,0.30)',
  'inset 0 0 14px 1px rgba(96,118,148,0.20)',
  'inset 10px 0 12px -10px rgba(96,118,148,0.30)',
  'inset -10px 0 12px -10px rgba(96,118,148,0.30)',
].join(', ');
// Tinted bodies (owner reference, glossy capsule): a bright top edge, a thick bright rim, the lower half darker, and
// light pooling at the bottom inside the rim.
const INNER_TINT = [
  'inset 0 2px 0 rgba(255,255,255,0.85)',
  'inset 0 0 0 1.75px rgba(255,255,255,0.5)',
  'inset 0 0 0 2.75px rgba(0,20,60,0.12)',
  'inset 0 -16px 18px -10px rgba(0,16,60,0.32)',
  'inset 0 -4px 8px -3px rgba(255,255,255,0.55)',
  'inset 2px 2px 3px -1px rgba(150,200,255,0.45)',
  'inset -2px -2px 3px -1px rgba(255,190,120,0.45)',
].join(', ');
// Cards (thick slab): a bevel, light along the top and left edge, shade along the bottom and right inside the rim.
const INNER_CARD = [
  'inset 0 0 0 1.5px rgba(255,255,255,1)',
  'inset 0 0 0 5px rgba(255,255,255,0.55)',
  'inset 0 0 0 6px rgba(120,140,168,0.16)',
  'inset 3px 3px 0 1px rgba(255,255,255,1)',
  'inset -3px -3px 0 1px rgba(110,130,160,0.20)',
  'inset 16px 16px 24px -18px rgba(255,255,255,1)',
  'inset -16px -18px 26px -18px rgba(96,118,148,0.32)',
].join(', ');

const DEPTH = [
  '0 0 0 0.5px rgba(23,35,44,0.14)',
  '0 1px 1px rgba(23,35,44,0.06)',
  '0 6px 14px -4px rgba(23,35,44,0.14)',
  '0 18px 36px -14px rgba(23,35,44,0.22)',
].join(', ');
// A slab sits higher: one more, wider layer under it.
const DEPTH_CARD = [
  '0 0 0 0.5px rgba(23,35,44,0.10)',
  '0 2px 3px rgba(23,35,44,0.06)',
  '0 10px 22px -8px rgba(23,35,44,0.16)',
  '0 28px 56px -18px rgba(23,35,44,0.26)',
].join(', ');
// Chromatic dispersion: light split by the edge falls warm at the bottom right and cool at the left.
const DISPERSE = '10px 12px 18px -10px rgba(255,150,60,0.5), -8px 10px 18px -12px rgba(70,160,255,0.50)';

const glow = (c: string) => `0 10px 24px -8px ${alpha(c, 0.55)}, 0 2px 6px -1px ${alpha(c, 0.3)}`;

// Rainbow glints where the curve splits the light (radial: native draws no conic gradients). A pill glints at its right
// end; a card at two opposite corners only, never along its whole border.
const GLINT =
  'radial-gradient(26px 70% at 100% 72%, rgba(255,190,90,0.42), rgba(160,130,255,0.22) 45%, rgba(90,200,255,0.16) 70%, rgba(255,255,255,0) 100%), ' +
  'radial-gradient(22px 60% at 0% 20%, rgba(110,180,255,0.24), rgba(255,255,255,0) 100%)';
const GLINT_CARD =
  'radial-gradient(80px 56px at 100% 100%, rgba(255,190,90,0.42), rgba(255,140,200,0.24) 35%, rgba(110,190,255,0.18) 60%, rgba(255,255,255,0) 100%), ' +
  'radial-gradient(70px 50px at 0% 0%, rgba(110,180,255,0.36), rgba(190,150,255,0.18) 45%, rgba(255,255,255,0) 100%)';

// The sheen keeps the label band (38-62 %) clear, so text sits on the plain body colour and keeps its contrast. Clear:
// a short specular streak under the top rim and a soft lip at the bottom.
const SHEEN_CLEAR =
  'radial-gradient(38% 16% at 50% 14%, rgba(255,255,255,0.95), rgba(255,255,255,0) 100%), ' +
  'linear-gradient(180deg, rgba(255,255,255,0.85) 0%, rgba(255,255,255,0.25) 30%, rgba(255,255,255,0) 38%, rgba(255,255,255,0) 62%, rgba(255,255,255,0.35) 100%)';
// Tinted: a glossy lens band over the top with a crisp lower edge, the lower half darker, light pooling at the bottom.
const SHEEN_TINT =
  'radial-gradient(96% 64% at 50% 0%, rgba(255,255,255,0.72), rgba(255,255,255,0.3) 56%, rgba(255,255,255,0) 58%), ' +
  'linear-gradient(180deg, rgba(255,255,255,0.3) 0%, rgba(255,255,255,0.1) 30%, rgba(255,255,255,0) 38%, rgba(0,0,0,0) 62%, rgba(0,10,40,0.16) 100%), ' +
  'radial-gradient(60% 34% at 50% 100%, rgba(255,255,255,0.3), rgba(255,255,255,0) 100%)';
// Card: light falling across the slab from its top-left edge.
const SHEEN_CARD =
  'linear-gradient(155deg, rgba(255,255,255,0.75) 0%, rgba(255,255,255,0.2) 16%, rgba(255,255,255,0) 30%, rgba(255,255,255,0) 82%, rgba(255,255,255,0.3) 100%)';

/**
 * α of a clear body and of the white band behind its label. The edges let the backdrop through; the band keeps the
 * label on at least `labelAlpha` white, which holds AA for inkSoft even over black with no credit for blur.
 */
const CLEAR_ALPHA: Record<Exclude<GlassTier, 'S'>, { edge: number; band: number }> = {
  W: { edge: 0.5, band: 0.5 },
  G1: { edge: 0.5, band: 0.5 },
  G2: { edge: 0.7, band: 0.5 },
  G3: { edge: 0.7, band: 0.5 },
  G3lite: { edge: 0.85, band: 0 },
};

/** The white a label on clear glass sits on at least, per tier: edge and band composited. */
export function labelAlpha(tier: Exclude<GlassTier, 'S'>): number {
  const { edge, band } = CLEAR_ALPHA[tier];
  return 1 - (1 - edge) * (1 - band);
}

/** Web blur of a clear body: a little brighter and more saturated than the backdrop, the magnified-lens feel. */
const LIQUID_BLUR = 'blur(14px) saturate(180%) brightness(1.06)';

const bandImage = (a: number) =>
  `linear-gradient(180deg, rgba(255,255,255,0) 0%, rgba(255,255,255,${a}) 28%, rgba(255,255,255,${a}) 72%, rgba(255,255,255,0) 100%)`;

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
 * `glow`: the colour a clear body glows; `card`: text anywhere, so no see-through edges.
 * Tier S returns empty layers: the caller keeps its solid look.
 */
export function liquidLook(
  tier: GlassTier,
  tone: LiquidTone,
  opts: { fill?: string; nested?: boolean; disperse?: boolean; glow?: LiquidTone; card?: boolean } = {},
): LiquidLook {
  if (tier === 'S') return { body: {}, sheen: {}, rim: {} };
  const clear = tone === 'clear';
  // A tinted body glows its own colour; a clear one may glow another (the amber of a warning toast).
  const hue = clear ? opts.glow : tone;
  const outer = [
    opts.card ? DEPTH_CARD : DEPTH,
    hue && hue !== 'clear' ? glow(toneColor(hue, opts.fill)) : null,
    opts.disperse === false ? null : DISPERSE,
  ];
  const blur = clear && tier === 'W' && !opts.nested;
  // Text may sit anywhere on a card, so a card is solid at the label floor all over.
  const band = CLEAR_ALPHA[tier];
  const a = opts.card ? { edge: labelAlpha(tier), band: 0 } : band;
  return {
    body: {
      // G1 lets Liquid Glass draw a clear body; the label band still holds the text floor.
      backgroundColor: clear ? `rgba(255,255,255,${a.edge})` : toneColor(tone, opts.fill),
      ...(clear && a.band ? ({ backgroundImage: bandImage(a.band) } as ViewStyle) : null),
      boxShadow: outer.filter(Boolean).join(', '),
      ...(blur ? ({ backdropFilter: LIQUID_BLUR } as ViewStyle) : null),
    },
    sheen: { backgroundImage: opts.card ? SHEEN_CARD : clear ? SHEEN_CLEAR : SHEEN_TINT },
    rim: {
      boxShadow: opts.card ? INNER_CARD : clear ? INNER_CLEAR : INNER_TINT,
      backgroundImage: opts.card ? GLINT_CARD : GLINT,
    } as ViewStyle,
  };
}

/**
 * Web only: a 1.5 px ring cut out of a conic gradient with a mask: crisp white, split into rainbow on two short arcs
 * (lower right, upper left), the way thick glass catches light at its curves. Native draws the corner glints instead.
 */
export const DISPERSION_RING = {
  padding: 1.5,
  backgroundImage:
    'conic-gradient(from 0deg, rgba(255,255,255,0.95) 0%, rgba(255,255,255,0.95) 23%, rgba(120,185,255,0.85) 26%, ' +
    'rgba(255,200,120,0.9) 29%, rgba(255,140,190,0.75) 31%, rgba(255,255,255,0.95) 34%, rgba(255,255,255,0.95) 73%, ' +
    'rgba(170,140,255,0.7) 76%, rgba(120,200,255,0.8) 79%, rgba(255,255,255,0.95) 83%, rgba(255,255,255,0.95) 100%)',
  maskImage: 'linear-gradient(#000 0 0), linear-gradient(#000 0 0)',
  maskClip: 'content-box, border-box',
  maskComposite: 'exclude',
  WebkitMaskImage: 'linear-gradient(#000 0 0), linear-gradient(#000 0 0)',
  WebkitMaskClip: 'content-box, border-box',
  WebkitMaskComposite: 'xor',
} as unknown as ViewStyle;

/** Floating surfaces (dialogs, sheets, the side rail) get the same inner light and dispersion as the controls. */
export const surfaceLight = { inner: INNER_CLEAR, disperse: DISPERSE } as const;

// Design tokens from DODA's design guide (05_디자인_가이드) and the Flutter tokens they replace.
// Colours from DODA's v1.9 design handoff (2026-12-03, handoff/uzipsa-theme.ts): the logo blue.
// `fill` (#2F6BE3) is for filled buttons and selected controls only, never for text: text emphasis uses `brand`.

export const light = {
  canvas: '#F7FAFB',
  surface: '#FFFFFF',
  surfaceHigh: '#F0F4F6',
  line: '#E3E9EC',
  ink: '#17232C',
  inkSoft: '#3A4A55',
  inkMuted: '#5A6B76',
  /** Switched-off and faint text, placeholders. */
  inkFaint: '#8C9AA3',
  brand: '#1F4FD1',
  /** Pressed state of brand and fill. */
  brandDeep: '#1A3FB0',
  fill: '#2F6BE3',
  primaryTint: '#E8EFFD',
  sunTint: '#FFF6D6',
  danger: '#B42318',
  badge: '#D93025',
  sunday: '#C8321F',
  saturday: '#2A44D6',
  /** Track of a switched-off switch. */
  switchOff: '#C9D3D9',
};

export type Palette = typeof light;
// Dark mode is not part of Version 1 (DODA left it untested); its palette moves over with the theme switch.

/** Status pills only (tint, text). */
export const statusHues = {
  consult: { tint: '#FFF6D6', text: '#8A6400' },
  requested: { tint: '#E8EFFD', text: '#1D4BC9' },
  paid: { tint: '#DDF5EC', text: '#0E7A55' },
  done: { tint: '#EEF0F3', text: '#374151' },
  cancelled: { tint: '#FDE8E8', text: '#B42318' },
} as const;

/** Photo-slot tint behind a service's art (detail hero). Unknown services take the bathroom tint, as before. */
const SERVICE_TINTS: Record<string, string> = {
  studio: '#FFF3D6',
  kitchen: '#FFE9E3',
  bathroom: '#E2F0FF',
  mattress: '#EEE9FF',
  aircon: '#DDF6FA',
  sofa: '#FFE6F0',
  move_out: '#DBF5EC',
  move_in: '#E7F6DA',
};
export const serviceTint = (code: string) => SERVICE_TINTS[code] ?? '#E2F0FF';

export const space = { xs: 4, sm: 8, md: 12, lg: 16, xl: 20, xxl: 24, xxxl: 32, huge: 48, gutter: 20 } as const;

export const radii = { chip: 10, input: 14, tile: 16, card: 20, sheet: 28, pill: 999 } as const;

/** About three sizes per screen: title, body, small muted label. */
export const type = {
  /** Amount on a payment card. */
  amount: { fontSize: 26, lineHeight: 34, fontWeight: '800', letterSpacing: -0.5 },
  headline: { fontSize: 22, lineHeight: 30, fontWeight: '700', letterSpacing: -0.4 },
  title: { fontSize: 19, lineHeight: 26, fontWeight: '700', letterSpacing: -0.3 },
  titleSmall: { fontSize: 17, lineHeight: 24, fontWeight: '600', letterSpacing: -0.2 },
  body: { fontSize: 15, lineHeight: 22, fontWeight: '400', letterSpacing: -0.2 },
  label: { fontSize: 13, lineHeight: 18, fontWeight: '600', letterSpacing: 0 },
  small: { fontSize: 13, lineHeight: 19, fontWeight: '400', letterSpacing: 0 },
} as const;

export const MIN_TOUCH = 44;

// WCAG 2.x relative luminance and contrast.
function channel(c: number): number {
  const s = c / 255;
  return s <= 0.04045 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
}

export function luminance(hex: string): number {
  const m = /^#?([0-9a-f]{6})$/i.exec(hex);
  if (!m?.[1]) throw new Error(`not a #RRGGBB colour: ${hex}`);
  const n = parseInt(m[1], 16);
  return 0.2126 * channel((n >> 16) & 255) + 0.7152 * channel((n >> 8) & 255) + 0.0722 * channel(n & 255);
}

export function contrast(a: string, b: string): number {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x) as [number, number];
  return (hi + 0.05) / (lo + 0.05);
}

/** Bold text of 16 px and more counts as large text: 3:1 is enough (WCAG 1.4.3). */
export const LARGE_TEXT_CONTRAST = 3;
/** Normal-size text, such as button labels: 4.5:1 (WCAG 1.4.3 AA). */
export const TEXT_CONTRAST = 4.5;

/**
 * Label colour for text on a filled background: white when it reaches the normal-text contrast, else whichever of
 * ink and white reads better. On the #2F6BE3 fill white reaches ~4.9:1, so labels and check marks there are white;
 * a lighter owner colour (console 설정) gets dark ink instead.
 */
export function readableOn(fill: string, ink: string = light.ink): string {
  const white = '#FFFFFF';
  if (contrast(fill, white) >= TEXT_CONTRAST) return white;
  return contrast(fill, ink) >= contrast(fill, white) ? ink : white;
}

/** How a device draws glass (design spec §2). S = solid: opaque surface + hairline, same geometry. */
export type GlassTier = 'G1' | 'G2' | 'W' | 'G3' | 'G3lite' | 'S';

export type TierInput = {
  os: string;
  /** iOS 26+ with Liquid Glass (expo-glass-effect `isLiquidGlassAvailable()`). */
  liquidGlass: boolean;
  /** Web: `CSS.supports('backdrop-filter', ...)`. */
  backdropFilter: boolean;
  /** Bytes; null when unknown. */
  totalMemory: number | null;
  yearClass: number | null;
  /** Android API level. */
  apiLevel?: number;
  lowPower: boolean;
  reduceTransparency: boolean;
  highContrast: boolean;
  /** Tone `field` or the in-app "투명 효과 끄기" switch. */
  forceSolid: boolean;
};

const LITE_MEMORY = 4 * 1024 ** 3;
const LITE_YEAR_CLASS = 2020;
const LITE_API_LEVEL = 30;

/** Decided once at start and again when an accessibility setting changes. */
export function pickTier(i: TierInput): GlassTier {
  if (i.reduceTransparency || i.highContrast || i.forceSolid) return 'S';
  if (i.os === 'web') return i.backdropFilter ? 'W' : 'G3';
  if (i.lowPower) return 'G3lite';
  if (i.os === 'ios') return i.liquidGlass ? 'G1' : 'G2';
  const lite =
    (i.totalMemory !== null && i.totalMemory < LITE_MEMORY) ||
    (i.yearClass !== null && i.yearClass < LITE_YEAR_CLASS) ||
    (i.apiLevel !== undefined && i.apiLevel <= LITE_API_LEVEL);
  return lite ? 'G3lite' : 'G3';
}

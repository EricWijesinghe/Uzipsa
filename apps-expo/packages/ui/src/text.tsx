import { Platform, StyleSheet, Text, type TextProps, type TextStyle } from 'react-native';

import { keepAll } from './keep-all';
import { light, type } from './tokens';

export { keepAll };

const webKeepAll = { wordBreak: 'keep-all' } as unknown as TextStyle;

export type Variant = keyof typeof type;

/** One font file per weight, as registered with expo-font. */
export type TextFaces = Record<'400' | '500' | '600' | '700' | '800', string>;

/**
 * The design's face (DODA's v1.9 handoff: Pretendard, SIL OFL 1.1; this subset is named Uzipsa Sans because the OFL
 * reserves the name Pretendard), one file per weight. The apps load these with expo-font before the first render.
 */
export const TEXT_FONT_FILES = {
  'UzipsaSans-Regular': require('../assets/fonts/UzipsaSans-Regular.otf'),
  'UzipsaSans-Medium': require('../assets/fonts/UzipsaSans-Medium.otf'),
  'UzipsaSans-SemiBold': require('../assets/fonts/UzipsaSans-SemiBold.otf'),
  'UzipsaSans-Bold': require('../assets/fonts/UzipsaSans-Bold.otf'),
  'UzipsaSans-ExtraBold': require('../assets/fonts/UzipsaSans-ExtraBold.otf'),
} as const;
export const TEXT_FACES: TextFaces = {
  '400': 'UzipsaSans-Regular',
  '500': 'UzipsaSans-Medium',
  '600': 'UzipsaSans-SemiBold',
  '700': 'UzipsaSans-Bold',
  '800': 'UzipsaSans-ExtraBold',
};

// Web: syllables the subset lacks come from the system's Korean face, as in the design's own stack (kit.css --font).
const WEB_FALLBACK = '-apple-system, "Apple SD Gothic Neo", "Malgun Gothic", system-ui, sans-serif';

let faces: TextFaces | null = null;
/** The app's text faces for Txt and Field. Unset keeps the platform font. Call once before the first render. */
export function setTextFont(next: TextFaces | null) {
  faces = next;
}

/** The face for a weight: the nearest file, and weight back to normal so no platform draws a fake bold over it. */
export function faceStyle(weight: TextStyle['fontWeight'] = '400'): TextStyle | null {
  if (!faces) return null;
  const n = weight === 'bold' ? 700 : weight === 'normal' ? 400 : Number(weight) || 400;
  const key = String(Math.min(800, Math.max(400, Math.round(n / 100) * 100))) as keyof TextFaces;
  const fontFamily = Platform.OS === 'web' ? `${faces[key]}, ${WEB_FALLBACK}` : faces[key];
  return { fontFamily, fontWeight: 'normal' };
}
export const textFont = () => faceStyle('400');

export interface TxtProps extends TextProps {
  variant?: Variant;
  color?: string;
  weight?: TextStyle['fontWeight'];
  children?: string | number | (string | number)[];
}

/** All app text: one of the type styles, Korean keep-all line breaking, font scale capped at 2×. */
export function Txt({ variant = 'body', color = light.ink, weight, style, children, ...rest }: TxtProps) {
  const text = Array.isArray(children) ? children.join('') : String(children ?? '');
  const web = Platform.OS === 'web';
  const flat = StyleSheet.flatten([type[variant], { color }, weight ? { fontWeight: weight } : null, style]);
  return (
    <Text maxFontSizeMultiplier={2} style={[flat, faceStyle(flat?.fontWeight), web ? webKeepAll : null]} {...rest}>
      {web ? text : keepAll(text)}
    </Text>
  );
}

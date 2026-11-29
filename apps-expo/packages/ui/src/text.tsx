import { Platform, Text, type TextProps, type TextStyle } from 'react-native';

import { keepAll } from './keep-all';
import { light, type } from './tokens';

export { keepAll };

const webKeepAll = { wordBreak: 'keep-all' } as unknown as TextStyle;

export type Variant = keyof typeof type;

let fontFamily: TextStyle | null = null;
/**
 * The app's text face (one CSS family whose weights pick the face), for Txt and Field. Unset keeps the platform font:
 * the customer app ships none yet. Call once before the first render.
 */
export function setTextFont(family: string | null) {
  fontFamily = family ? { fontFamily: family } : null;
}
export const textFont = () => fontFamily;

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
  return (
    <Text
      maxFontSizeMultiplier={2}
      style={[
        type[variant],
        fontFamily,
        { color },
        weight ? { fontWeight: weight } : null,
        web ? webKeepAll : null,
        style,
      ]}
      {...rest}
    >
      {web ? text : keepAll(text)}
    </Text>
  );
}

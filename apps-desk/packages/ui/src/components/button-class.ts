import { cx } from '../internal/cx';

export type ButtonVariant = 'default' | 'primary' | 'subtle' | 'accentText' | 'danger';
export type ButtonSize = 's' | 'm' | 'l';

export interface ButtonStyle {
  // primary 는 한 화면에 하나만 쓴다.
  readonly variant?: ButtonVariant;
  readonly size?: ButtonSize;
  readonly block?: boolean;
}

const VARIANT_CLASS: Record<ButtonVariant, string> = {
  default: '',
  primary: 'btn--primary',
  subtle: 'btn--subtle',
  accentText: 'btn--accent-text',
  danger: 'btn--danger',
};

const SIZE_CLASS: Record<ButtonSize, string> = { s: 'btn--s', m: '', l: 'btn--l' };

// 버튼 모양의 class. 버튼이 아닌 요소(화면을 옮기는 링크)를 버튼처럼 보이게 할 때도 쓴다.
export function buttonClassName(
  { variant = 'default', size = 'm', block = false }: ButtonStyle = {},
  extra?: string,
): string {
  return cx('btn', VARIANT_CLASS[variant], SIZE_CLASS[size], block && 'btn--block', extra);
}

import { buttonClassName } from './button-class';

import type { ButtonStyle } from './button-class';
import type { ComponentProps, MouseEvent, ReactElement } from 'react';

export interface ButtonProps extends Omit<ComponentProps<'button'>, 'type'>, ButtonStyle {
  readonly type?: 'button' | 'submit' | 'reset';
  // 일이 끝나기를 기다리는 동안. 글자 대신 점 세 개가 보이고 눌러도 반응하지 않는다.
  readonly loading?: boolean;
}

export function Button({
  variant = 'default',
  size = 'm',
  block = false,
  loading = false,
  type = 'button',
  className,
  onClick,
  children,
  ...rest
}: ButtonProps): ReactElement {
  const handleClick = (event: MouseEvent<HTMLButtonElement>): void => {
    if (loading) {
      // disabled 로 막으면 초점을 잃고 흐려진다. 누름만 삼킨다(submit 이 두 번 나가지 않게).
      event.preventDefault();
      return;
    }
    onClick?.(event);
  };

  return (
    <button
      {...rest}
      type={type}
      className={buttonClassName({ variant, size, block }, className)}
      data-loading={loading ? 'true' : undefined}
      aria-busy={loading ? true : undefined}
      onClick={handleClick}
    >
      {children}
    </button>
  );
}

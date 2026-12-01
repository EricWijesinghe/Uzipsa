import { Icon } from '../icons/Icon';
import { cx } from '../internal/cx';

import type { IconName } from '../icons/shapes';
import type { ComponentProps, ReactElement } from 'react';

export interface ToggleProps extends Omit<
  ComponentProps<'button'>,
  'type' | 'aria-pressed' | 'onChange' | 'onClick'
> {
  readonly pressed: boolean;
  readonly onPressedChange: (pressed: boolean) => void;
  readonly icon?: IconName;
}

// 켜고 끄는 거름 조건(예: '내가 받은 전화').
export function Toggle({
  pressed,
  onPressedChange,
  icon,
  className,
  children,
  ...rest
}: ToggleProps): ReactElement {
  return (
    <button
      {...rest}
      type="button"
      className={cx('toggle', className)}
      aria-pressed={pressed}
      onClick={() => {
        onPressedChange(!pressed);
      }}
    >
      {icon !== undefined && <Icon name={icon} size={14} />}
      {children}
    </button>
  );
}

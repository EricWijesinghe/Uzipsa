import { Icon } from '../icons/Icon';
import { cx } from '../internal/cx';

import { Tooltip } from './Tooltip';

import type { IconName } from '../icons/shapes';
import type { ComponentProps, ReactElement } from 'react';

export interface IconButtonProps extends Omit<
  ComponentProps<'button'>,
  'type' | 'children' | 'aria-label'
> {
  readonly icon: IconName;
  // 무엇을 하는 버튼인지. 화면 낭독기가 읽고, 마우스를 올리면 말풍선으로도 보인다.
  readonly label: string;
  readonly shortcut?: string;
  readonly size?: 's' | 'm';
  // 켜고 끄는 버튼일 때만 준다.
  readonly pressed?: boolean;
}

export function IconButton({
  icon,
  label,
  shortcut,
  size = 'm',
  pressed,
  className,
  ...rest
}: IconButtonProps): ReactElement {
  return (
    <Tooltip label={label} shortcut={shortcut}>
      <button
        {...rest}
        type="button"
        className={cx('icon-btn', size === 's' && 'icon-btn--s', className)}
        aria-label={label}
        aria-pressed={pressed}
      >
        <Icon name={icon} size={size === 's' ? 14 : 16} />
      </button>
    </Tooltip>
  );
}

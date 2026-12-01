import { cx } from '../internal/cx';

import type { ComponentProps, ReactElement } from 'react';

export interface SwitchProps extends Omit<
  ComponentProps<'button'>,
  'type' | 'role' | 'aria-checked' | 'aria-label' | 'onChange' | 'onClick' | 'children'
> {
  readonly checked: boolean;
  readonly onChange: (checked: boolean) => void;
  // 무엇을 켜고 끄는지(화면 낭독기용). 보이는 글자는 옆에 따로 둔다.
  readonly label: string;
}

export function Switch({
  checked,
  onChange,
  label,
  className,
  ...rest
}: SwitchProps): ReactElement {
  return (
    <button
      {...rest}
      type="button"
      role="switch"
      className={cx('switch', className)}
      aria-checked={checked}
      aria-label={label}
      onClick={() => {
        onChange(!checked);
      }}
    />
  );
}

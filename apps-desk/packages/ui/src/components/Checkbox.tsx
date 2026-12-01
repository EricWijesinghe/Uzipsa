import { cx } from '../internal/cx';

import type { ComponentProps, ReactElement, ReactNode } from 'react';

export interface CheckboxProps extends Omit<
  ComponentProps<'input'>,
  'type' | 'checked' | 'onChange' | 'children'
> {
  readonly checked: boolean;
  readonly onChange: (checked: boolean) => void;
  // 상자 옆에 보이는 글자. 글자를 눌러도 켜지고 꺼진다.
  readonly children: ReactNode;
}

export function Checkbox({
  checked,
  onChange,
  className,
  children,
  ...rest
}: CheckboxProps): ReactElement {
  return (
    <label className={cx('check-row', className)}>
      <input
        {...rest}
        type="checkbox"
        className="check"
        checked={checked}
        onChange={(event) => {
          onChange(event.currentTarget.checked);
        }}
      />
      {children}
    </label>
  );
}

import { cx } from '../internal/cx';

import { useControlAttributes } from './field-context';

import type { ComponentProps, ReactElement } from 'react';

export interface InputProps extends Omit<ComponentProps<'input'>, 'size'> {
  readonly size?: 's' | 'm' | 'l';
  readonly invalid?: boolean | undefined;
}

export function Input({
  size = 'm',
  invalid,
  id,
  className,
  'aria-describedby': describedBy,
  ...rest
}: InputProps): ReactElement {
  const control = useControlAttributes({ id, describedBy, invalid });
  return (
    <input
      {...rest}
      {...control}
      className={cx('input', size === 's' && 'input--s', size === 'l' && 'input--l', className)}
    />
  );
}

export interface TextareaProps extends ComponentProps<'textarea'> {
  readonly invalid?: boolean | undefined;
}

export function Textarea({
  invalid,
  id,
  className,
  'aria-describedby': describedBy,
  ...rest
}: TextareaProps): ReactElement {
  const control = useControlAttributes({ id, describedBy, invalid });
  return <textarea {...rest} {...control} className={cx('textarea', className)} />;
}

export interface SelectProps extends Omit<ComponentProps<'select'>, 'size'> {
  readonly size?: 's' | 'm';
}

// 운영체제의 선택 상자를 그대로 쓴다. 항목은 <option> 으로 넣는다.
export function Select({
  size = 'm',
  id,
  className,
  'aria-describedby': describedBy,
  children,
  ...rest
}: SelectProps): ReactElement {
  const control = useControlAttributes({ id, describedBy });
  return (
    <select {...rest} {...control} className={cx('select', size === 's' && 'select--s', className)}>
      {children}
    </select>
  );
}

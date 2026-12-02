import { useId, useMemo } from 'react';

import { cx } from '../internal/cx';

import { FieldContext } from './field-context';

import type { FieldControl } from './field-context';
import type { ReactElement, ReactNode } from 'react';

export interface FieldProps {
  readonly label: string;
  readonly hint?: string | undefined;
  // 있으면 안내 대신 오류를 보이고 입력칸을 잘못된 상태로 표시한다.
  readonly error?: string | undefined;
  readonly className?: string;
  readonly children: ReactNode;
}

export function Field({ label, hint, error, className, children }: FieldProps): ReactElement {
  const id = useId();
  const messageId = `${id}-message`;
  const message = error ?? hint;
  const invalid = error !== undefined;

  const control = useMemo<FieldControl>(
    () => ({ id, describedBy: message === undefined ? undefined : messageId, invalid }),
    [id, message, messageId, invalid],
  );

  return (
    <div className={cx('field', className)}>
      <label className="field__label" htmlFor={id}>
        {label}
      </label>
      <FieldContext value={control}>{children}</FieldContext>
      {message !== undefined && (
        <span id={messageId} className={invalid ? 'field__error' : 'field__hint'}>
          {message}
        </span>
      )}
    </div>
  );
}

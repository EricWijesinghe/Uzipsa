import { NumberField } from '@base-ui/react/number-field';

import { t } from '../i18n/i18n';
import { Icon } from '../icons/Icon';
import { cx } from '../internal/cx';

import { useControlAttributes } from './field-context';

import type { ComponentProps, FocusEvent, ReactElement } from 'react';

export interface NumberBoxProps extends Pick<ComponentProps<'input'>, 'aria-label'> {
  // 칸이 비어 있으면 null 이다.
  readonly value: number | null;
  readonly onChange: (value: number | null) => void;
  readonly min?: number;
  readonly max?: number;
  readonly step?: number;
  // 숫자 뒤에 붙는 단위(예: '평').
  readonly unit?: string;
  readonly size?: 'm' | 'l';
  readonly disabled?: boolean;
  readonly id?: string;
  readonly className?: string;
}

function selectAll(event: FocusEvent<HTMLInputElement>): void {
  event.currentTarget.select();
}

export function NumberBox({
  value,
  onChange,
  min,
  max,
  step = 1,
  unit,
  size = 'm',
  disabled = false,
  id,
  className,
  'aria-label': ariaLabel,
}: NumberBoxProps): ReactElement {
  const control = useControlAttributes({ id });
  return (
    <NumberField.Root
      id={control.id}
      value={value}
      onValueChange={(next) => {
        onChange(next);
      }}
      min={min}
      max={max}
      step={step}
      disabled={disabled}
    >
      <NumberField.Group className={cx('numbox', size === 'l' && 'numbox--l', className)}>
        {/* 칸에 들어오면 전체를 골라 둔다 — 지우지 않고 바로 새 숫자를 칠 수 있게. */}
        <NumberField.Input
          className="numbox__input"
          aria-label={ariaLabel}
          aria-describedby={control['aria-describedby']}
          aria-invalid={control['aria-invalid']}
          onFocus={selectAll}
        />
        {unit !== undefined && <span className="numbox__unit">{unit}</span>}
        <span className="numbox__spin">
          <NumberField.Increment aria-label={t('늘리기')}>
            <Icon name="chevron-up" size={12} />
          </NumberField.Increment>
          <NumberField.Decrement aria-label={t('줄이기')}>
            <Icon name="chevron-down" size={12} />
          </NumberField.Decrement>
        </span>
      </NumberField.Group>
    </NumberField.Root>
  );
}

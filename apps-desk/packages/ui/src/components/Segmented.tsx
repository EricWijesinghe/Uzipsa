import { Radio } from '@base-ui/react/radio';
import { RadioGroup } from '@base-ui/react/radio-group';

import { cx } from '../internal/cx';

import type { ReactElement } from 'react';

export interface SegmentedOption<Value extends string> {
  readonly value: Value;
  readonly label: string;
  // 이름 옆에 흐리게 붙는 수(그 조건에 드는 것이 몇인지).
  readonly count?: number;
}

export interface SegmentedProps<Value extends string> {
  readonly value: Value;
  readonly onChange: (value: Value) => void;
  readonly options: readonly SegmentedOption<Value>[];
  // 무엇을 고르는 묶음인지(화면 낭독기용).
  readonly label: string;
  readonly size?: 's' | 'm';
  // 보기만 하고 바꿀 수 없을 때.
  readonly disabled?: boolean;
  readonly className?: string;
}

// 여럿 중 하나만 고르는 분절 버튼. 늘 하나가 골라져 있다. 화살표 키로 옮긴다.
export function Segmented<Value extends string>({
  value,
  onChange,
  options,
  label,
  size = 'm',
  disabled = false,
  className,
}: SegmentedProps<Value>): ReactElement {
  const handleChange = (next: unknown): void => {
    const match = options.find((option) => option.value === next);
    if (match !== undefined) {
      onChange(match.value);
    }
  };

  return (
    <RadioGroup
      className={cx('seg', size === 's' && 'seg--s', className)}
      aria-label={label}
      value={value}
      disabled={disabled}
      onValueChange={handleChange}
    >
      {options.map((option) => (
        <Radio.Root key={option.value} className="seg__item" value={option.value}>
          {option.label}
          {option.count !== undefined && (
            <>
              {' '}
              <span className="seg__count">{option.count}</span>
            </>
          )}
        </Radio.Root>
      ))}
    </RadioGroup>
  );
}

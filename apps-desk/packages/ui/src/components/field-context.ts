import { createContext, use } from 'react';

import type { ComponentProps } from 'react';

export interface FieldControl {
  readonly id: string;
  readonly describedBy: string | undefined;
  readonly invalid: boolean;
}

export const FieldContext = createContext<FieldControl | null>(null);

export type ControlAttributes = Pick<
  ComponentProps<'input'>,
  'id' | 'aria-describedby' | 'aria-invalid'
>;

interface ControlOverrides {
  readonly id?: string | undefined;
  readonly describedBy?: string | undefined;
  readonly invalid?: boolean | undefined;
}

// 입력 컴포넌트가 자기를 감싼 Field 의 라벨 · 안내 · 오류와 이어지게 한다. 직접 준 값이 있으면 그것이 이긴다.
export function useControlAttributes(overrides: ControlOverrides): ControlAttributes {
  const field = use(FieldContext);
  const invalid = overrides.invalid ?? field?.invalid ?? false;
  return {
    id: overrides.id ?? field?.id,
    'aria-describedby': overrides.describedBy ?? field?.describedBy,
    'aria-invalid': invalid ? true : undefined,
  };
}

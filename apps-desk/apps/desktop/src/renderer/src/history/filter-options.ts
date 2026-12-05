import { t } from '@desk/ui';

import type { MenuChoiceOption } from '@desk/ui';

// "전체"(거르지 않음)를 고른 값.
export const ALL = '';

interface Named {
  // 지역 · 직원은 글자(regions.code · UUID), 브랜드 · 유입 경로는 번호다.
  readonly id: number | string;
  readonly name: string;
}

// 이름 붙은 것들(브랜드 · 지역 · 유입 경로 · 상담사)을 고르는 목록. 맨 위는 "전체"다.
export function namedOptions(list: readonly Named[]): MenuChoiceOption[] {
  return [
    { value: ALL, label: t('전체') },
    ...list.map((each) => ({ value: String(each.id), label: each.name })),
  ];
}

// 고른 값을 번호로. "전체"면 null 이다.
export function idOf(value: string): number | null {
  return value === ALL ? null : Number(value);
}

// 고른 값을 글자 id 로(지역 코드 · 직원 UUID). "전체"면 null 이다.
export function keyOf(value: string): string | null {
  return value === ALL ? null : value;
}

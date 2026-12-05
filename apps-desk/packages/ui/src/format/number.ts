import { t } from '../i18n/i18n';

const numberFormat = new Intl.NumberFormat('ko-KR');

export function formatNumber(value: number): string {
  return numberFormat.format(value);
}

// 금액과 '원' 사이를 띄우지 않는다.
export function formatWon(value: number): string {
  return t('{0}원', numberFormat.format(value));
}

// 배율. 소수 셋째 자리까지만 보이고 끝의 0 은 뗀다(×0.93, ×2).
export function formatMultiplier(value: number): string {
  return `×${String(Math.round(value * 1000) / 1000)}`;
}

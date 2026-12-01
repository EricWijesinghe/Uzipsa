import { describe, expect, it } from 'vitest';

import { formatMultiplier, formatNumber, formatWon } from './number';

describe('formatNumber', () => {
  it('세 자리마다 쉼표를 넣는다', () => {
    expect(formatNumber(1234567)).toBe('1,234,567');
    expect(formatNumber(0)).toBe('0');
  });
});

describe('formatWon', () => {
  it("금액과 '원'을 붙여 쓴다", () => {
    expect(formatWon(416640)).toBe('416,640원');
  });
});

describe('formatMultiplier', () => {
  it('끝의 0 을 떼고 곱하기 기호를 붙인다', () => {
    expect(formatMultiplier(2)).toBe('×2');
    expect(formatMultiplier(0.93)).toBe('×0.93');
    expect(formatMultiplier(1.15)).toBe('×1.15');
  });

  it('소수 셋째 자리까지만 보인다', () => {
    expect(formatMultiplier(1.23456)).toBe('×1.235');
  });
});

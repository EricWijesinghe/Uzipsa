import { describe, expect, it } from '@jest/globals';
import { formatKoreanPhone, isMobile, phoneDigits } from '../src';

describe('formatKoreanPhone', () => {
  it.each([
    ['01012345678', '010-1234-5678'],
    ['+82 10 1234 5678', '010-1234-5678'],
    ['0212345678', '02-1234-5678'],
    ['0311234567', '031-123-4567'],
    ['010', '010'],
    ['010123', '010-123'],
    ['01012345', '010-123-45'],
  ])('%s -> %s', (raw, out) => {
    expect(formatKoreanPhone(raw)).toBe(out);
  });
});

describe('isMobile', () => {
  it('accepts 010 numbers and rejects landlines', () => {
    expect(isMobile('010-1234-5678')).toBe(true);
    expect(isMobile('02-1234-5678')).toBe(false);
    expect(phoneDigits('010-1234-5678')).toBe('01012345678');
  });
});

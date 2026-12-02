import { describe, expect, it } from 'vitest';

import { formatPhone } from './phone';

describe('formatPhone', () => {
  it('휴대폰 · 070 은 3-4-4 로 끊는다', () => {
    expect(formatPhone('01023457788')).toBe('010-2345-7788');
    expect(formatPhone('07012340002')).toBe('070-1234-0002');
  });

  it('050 은 앞 네 자리를 한 묶음으로 본다', () => {
    expect(formatPhone('050712340001')).toBe('0507-1234-0001');
    expect(formatPhone('05021234567')).toBe('0502-123-4567');
  });

  it('서울 번호는 지역 번호가 두 자리다', () => {
    expect(formatPhone('0212345678')).toBe('02-1234-5678');
    expect(formatPhone('021234567')).toBe('02-123-4567');
  });

  it('그 밖의 지역 번호는 세 자리다', () => {
    expect(formatPhone('0611234567')).toBe('061-123-4567');
    expect(formatPhone('06112345678')).toBe('061-1234-5678');
  });

  it('이미 끊어 적은 번호도 다시 맞춘다', () => {
    expect(formatPhone('010 2345 7788')).toBe('010-2345-7788');
    expect(formatPhone('010-2345-7788')).toBe('010-2345-7788');
  });

  it('모양을 모르는 번호는 숫자만 돌려준다', () => {
    expect(formatPhone('15881234')).toBe('15881234');
    expect(formatPhone('')).toBe('');
  });
});

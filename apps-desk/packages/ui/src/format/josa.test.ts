import { describe, expect, it } from 'vitest';

import { withJosa } from './josa';

describe('withJosa', () => {
  it('받침이 있으면 을 · 이 · 은 · 과를 붙인다', () => {
    expect(withJosa('맑은집', '을를')).toBe('맑은집을');
    expect(withJosa('맑은집', '이가')).toBe('맑은집이');
    expect(withJosa('맑은집', '은는')).toBe('맑은집은');
    expect(withJosa('맑은집', '과와')).toBe('맑은집과');
  });

  it('받침이 없으면 를 · 가 · 는 · 와를 붙인다', () => {
    expect(withJosa('번호', '을를')).toBe('번호를');
    expect(withJosa('번호', '이가')).toBe('번호가');
    expect(withJosa('번호', '은는')).toBe('번호는');
    expect(withJosa('번호', '과와')).toBe('번호와');
  });

  it("'으로'는 받침이 없거나 ㄹ 받침이면 '로'다", () => {
    expect(withJosa('이상담', '으로')).toBe('이상담으로');
    expect(withJosa('새로', '으로')).toBe('새로로');
    expect(withJosa('서울', '으로')).toBe('서울로');
  });

  it('숫자로 끝나면 읽는 소리의 받침을 따른다', () => {
    expect(withJosa('자리 1', '을를')).toBe('자리 1을');
    expect(withJosa('자리 3', '이가')).toBe('자리 3이');
    expect(withJosa('자리 4', '을를')).toBe('자리 4를');
    expect(withJosa('자리 10', '은는')).toBe('자리 10은');
    expect(withJosa('자리 6', '으로')).toBe('자리 6으로');
    expect(withJosa('자리 7', '으로')).toBe('자리 7로');
    expect(withJosa('자리 2', '으로')).toBe('자리 2로');
  });

  it('한글도 숫자도 아닌 글자로 끝나면 받침이 없는 것으로 본다', () => {
    expect(withJosa('Kim', '으로')).toBe('Kim로');
    expect(withJosa('', '을를')).toBe('를');
  });
});

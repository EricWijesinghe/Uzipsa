import { describe, expect, it } from 'vitest';

import { dateForKey } from './calendar-keys';
import { toYmd } from './dates';

const from = new Date(2026, 10, 10);
const moved = (key: string, start = from): string | null => {
  const next = dateForKey(key, start);
  return next === null ? null : toYmd(next);
};

describe('dateForKey', () => {
  it('좌우 화살표는 하루, 위아래 화살표는 한 주를 옮긴다', () => {
    expect(moved('ArrowLeft')).toBe('2026-11-09');
    expect(moved('ArrowRight')).toBe('2026-11-11');
    expect(moved('ArrowUp')).toBe('2026-11-03');
    expect(moved('ArrowDown')).toBe('2026-11-17');
  });

  it('PageUp · PageDown 은 한 달을 옮긴다', () => {
    expect(moved('PageUp')).toBe('2026-10-10');
    expect(moved('PageDown')).toBe('2026-12-10');
  });

  it('같은 날짜가 없는 달에서는 마지막 날에 선다', () => {
    expect(moved('PageUp', new Date(2026, 2, 31))).toBe('2026-02-28');
    expect(moved('PageDown', new Date(2026, 0, 31))).toBe('2026-02-28');
  });

  it('다른 키는 날짜를 옮기지 않는다', () => {
    expect(moved('Enter')).toBeNull();
    expect(moved('a')).toBeNull();
    expect(moved('toString')).toBeNull();
  });
});

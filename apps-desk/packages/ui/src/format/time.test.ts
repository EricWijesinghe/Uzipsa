import { describe, expect, it } from 'vitest';

import { formatClock, formatDuration, formatMonthDay, formatTime, formatWhen } from './time';

const now = new Date(2026, 10, 10, 10, 42);

describe('formatTime', () => {
  it('24시간으로 두 자리씩 적는다', () => {
    expect(formatTime(new Date(2026, 10, 10, 9, 5))).toBe('09:05');
    expect(formatTime(new Date(2026, 10, 10, 15, 20))).toBe('15:20');
  });
});

describe('formatMonthDay', () => {
  it('월과 일을 적는다', () => {
    expect(formatMonthDay(new Date(2026, 10, 3))).toBe('11월 3일');
  });
});

describe('formatWhen', () => {
  it('오늘이면 시각만 보인다', () => {
    expect(formatWhen(new Date(2026, 10, 10, 9, 5), now)).toBe('09:05');
  });

  it("어제면 '어제'를 붙인다", () => {
    expect(formatWhen(new Date(2026, 10, 9, 23, 59), now)).toBe('어제 23:59');
  });

  it('올해면 날짜와 시각을 보인다', () => {
    expect(formatWhen(new Date(2026, 10, 3, 15, 20), now)).toBe('11월 3일 15:20');
  });

  it('다른 해면 날짜만 보인다', () => {
    expect(formatWhen(new Date(2025, 11, 31, 15, 20), now)).toBe('2025년 12월 31일');
  });

  it('자정을 막 넘긴 시각은 하루 차이로 센다', () => {
    const justAfterMidnight = new Date(2026, 10, 10, 0, 1);
    expect(formatWhen(new Date(2026, 10, 9, 23, 58), justAfterMidnight)).toBe('어제 23:58');
  });
});

describe('formatDuration', () => {
  it('1분이 안 되면 초만 적는다', () => {
    expect(formatDuration(45)).toBe('45초');
    expect(formatDuration(0)).toBe('0초');
  });

  it('초가 0 이면 분만 적는다', () => {
    expect(formatDuration(360)).toBe('6분');
  });

  it('분과 초를 함께 적는다', () => {
    expect(formatDuration(378)).toBe('6분 18초');
  });
});

describe('formatClock', () => {
  it('분:초로 적는다', () => {
    expect(formatClock(12)).toBe('00:12');
    expect(formatClock(725)).toBe('12:05');
  });

  it('소수와 음수를 다듬는다', () => {
    expect(formatClock(12.9)).toBe('00:12');
    expect(formatClock(-3)).toBe('00:00');
  });

  it('한 시간이 넘어도 분으로 센다', () => {
    expect(formatClock(3725)).toBe('62:05');
  });
});

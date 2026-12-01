import { describe, expect, it } from 'vitest';

import { parseServerDateTime, toServerDate, untilNextServerDay } from './server-time';

describe('서버 시각 읽기', () => {
  it('시간대 표시가 없는 서버 시각을 한국 시간으로 읽는다', () => {
    expect(parseServerDateTime('2026-11-10T14:05:07')?.toISOString()).toBe(
      '2026-11-10T05:05:07.000Z',
    );
  });

  it('우집사 서버의 RFC 3339 시각은 붙어 온 시간대대로 읽는다', () => {
    expect(parseServerDateTime('2026-11-10T05:05:07.123456Z')?.toISOString()).toBe(
      '2026-11-10T05:05:07.123Z',
    );
    expect(parseServerDateTime('2026-11-10T14:05:07+09:00')?.toISOString()).toBe(
      '2026-11-10T05:05:07.000Z',
    );
  });

  it('마이크로초까지 와도 밀리초에서 자른다', () => {
    expect(parseServerDateTime('2026-11-10T14:05:07.123456')?.toISOString()).toBe(
      '2026-11-10T05:05:07.123Z',
    );
    expect(parseServerDateTime('2026-11-10T14:05:07.5')?.toISOString()).toBe(
      '2026-11-10T05:05:07.500Z',
    );
  });

  it('자정을 넘는 시각은 날짜가 하루 당겨진다', () => {
    expect(parseServerDateTime('2026-11-10T00:30:00')?.toISOString()).toBe(
      '2026-11-09T15:30:00.000Z',
    );
  });

  it.each([
    '',
    '2026-11-10',
    '2026-11-10 14:05:07',
    '2026-11-10T14:05:07+9',
    '2026-13-40T99:99:99',
  ])('서버 시각 모양이 아니면 null 이다: %s', (text) => {
    expect(parseServerDateTime(text)).toBeNull();
  });
});

describe('서버 달력의 날짜', () => {
  it('그 순간이 한국 시간으로 며칠인지 적는다. PC 의 시간대와 상관없다', () => {
    expect(toServerDate(new Date('2026-11-10T14:05:00+09:00'))).toBe('2026-11-10');
    expect(toServerDate(new Date('2026-11-09T15:00:00Z'))).toBe('2026-11-10');
    expect(toServerDate(new Date('2026-11-09T14:59:59Z'))).toBe('2026-11-09');
  });

  it('날이 바뀔 때까지 남은 시간을 안다', () => {
    expect(untilNextServerDay(new Date('2026-11-10T23:59:30+09:00'))).toBe(30_000);
    expect(untilNextServerDay(new Date('2026-11-10T00:00:00+09:00'))).toBe(86_400_000);
  });
});

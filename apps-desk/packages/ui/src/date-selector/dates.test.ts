import { describe, expect, it } from 'vitest';

import {
  addDays,
  describeRange,
  diffDays,
  isInRange,
  isSelectable,
  monthWeeks,
  normalizeRange,
  parseYmd,
  rangeLength,
  rangePresets,
  shiftRange,
  toYmd,
  widestLabel,
} from './dates';

const today = new Date(2026, 10, 10);
const limits = { today };
const day = (month: number, date: number): Date => new Date(2026, month - 1, date);

describe('날짜 계산', () => {
  it('달과 해를 넘겨 더한다', () => {
    expect(toYmd(addDays(day(11, 30), 1))).toBe('2026-12-01');
    expect(toYmd(addDays(day(1, 1), -1))).toBe('2025-12-31');
  });

  it('며칠 차이인지 센다', () => {
    expect(diffDays(day(11, 3), day(11, 10))).toBe(7);
    expect(diffDays(day(11, 10), day(11, 3))).toBe(-7);
    expect(diffDays(new Date(2026, 10, 10, 23, 59), new Date(2026, 10, 11, 0, 1))).toBe(1);
  });
});

describe('toYmd · parseYmd', () => {
  it('두 자리로 채워 적는다', () => {
    expect(toYmd(day(3, 5))).toBe('2026-03-05');
  });

  it('적은 것을 다시 읽으면 같은 날이다', () => {
    expect(parseYmd('2026-11-05')).toStrictEqual(day(11, 5));
  });

  it('모양이 틀리거나 없는 날짜면 null', () => {
    expect(parseYmd('2026-11-5')).toBeNull();
    expect(parseYmd('2026-02-30')).toBeNull();
    expect(parseYmd('')).toBeNull();
  });
});

describe('isSelectable', () => {
  it('오늘까지만 고를 수 있다', () => {
    expect(isSelectable(day(11, 10), limits)).toBe(true);
    expect(isSelectable(day(11, 11), limits)).toBe(false);
  });

  it('min 앞은 고를 수 없다', () => {
    const withMin = { today, min: day(11, 3) };
    expect(isSelectable(day(11, 3), withMin)).toBe(true);
    expect(isSelectable(day(11, 2), withMin)).toBe(false);
  });
});

describe('normalizeRange', () => {
  it('앞뒤가 바뀌면 바로잡는다', () => {
    const range = normalizeRange(day(11, 8), day(11, 3), limits);
    expect([toYmd(range.from), toYmd(range.to)]).toStrictEqual(['2026-11-03', '2026-11-08']);
  });

  it('오늘 뒤는 오늘로 당긴다', () => {
    const range = normalizeRange(day(11, 8), day(11, 20), limits);
    expect(toYmd(range.to)).toBe('2026-11-10');
  });

  it('min 앞은 min 으로 당긴다', () => {
    const range = normalizeRange(day(10, 1), day(11, 8), { today, min: day(11, 3) });
    expect(toYmd(range.from)).toBe('2026-11-03');
  });
});

describe('rangeLength · isInRange', () => {
  const range = { from: day(11, 3), to: day(11, 8) };

  it('양 끝을 포함해 센다', () => {
    expect(rangeLength(range)).toBe(6);
    expect(rangeLength({ from: today, to: today })).toBe(1);
  });

  it('양 끝도 구간 안이다', () => {
    expect(isInRange(day(11, 3), range)).toBe(true);
    expect(isInRange(day(11, 8), range)).toBe(true);
    expect(isInRange(day(11, 9), range)).toBe(false);
  });
});

describe('shiftRange', () => {
  const shifted = (from: Date, to: Date, direction: -1 | 1, min?: Date): string[] | null => {
    const next = shiftRange({ from, to }, direction, { today, min });
    return next === null ? null : [toYmd(next.from), toYmd(next.to)];
  };

  it('하루는 하루씩 옮긴다', () => {
    expect(shifted(day(11, 5), day(11, 5), -1)).toStrictEqual(['2026-11-04', '2026-11-04']);
  });

  it('구간은 그 길이만큼 옮긴다', () => {
    expect(shifted(day(11, 4), day(11, 10), -1)).toStrictEqual(['2026-10-28', '2026-11-03']);
  });

  it('오늘을 넘으면 옮기지 않는다', () => {
    expect(shifted(today, today, 1)).toBeNull();
    expect(shifted(day(11, 6), day(11, 8), 1)).toBeNull();
  });

  it('min 을 넘으면 옮기지 않는다', () => {
    expect(shifted(day(11, 3), day(11, 3), -1, day(11, 3))).toBeNull();
  });
});

describe('describeRange', () => {
  it('하루는 요일을 붙이고 오늘 · 어제를 알린다', () => {
    expect(describeRange({ from: today, to: today }, today)).toStrictEqual({
      main: '11월 10일 (화)',
      note: '오늘',
    });
    expect(describeRange({ from: day(11, 9), to: day(11, 9) }, today).note).toBe('어제');
    expect(describeRange({ from: day(11, 5), to: day(11, 5) }, today)).toStrictEqual({
      main: '11월 5일 (목)',
      note: null,
    });
  });

  it('구간은 양 끝과 일수를 적는다', () => {
    expect(describeRange({ from: day(11, 3), to: day(11, 8) }, today)).toStrictEqual({
      main: '11월 3일 ~ 11월 8일',
      note: '6일',
    });
  });

  it("오늘로 끝나는 7일 · 30일은 '최근'으로 적는다", () => {
    expect(describeRange({ from: day(11, 4), to: today }, today).note).toBe('최근 7일');
    expect(describeRange({ from: day(10, 12), to: today }, today).note).toBe('최근 30일');
  });

  it('해가 다르면 연도까지 적는다', () => {
    const range = { from: new Date(2025, 11, 30), to: day(1, 2) };
    expect(describeRange(range, today).main).toBe('2025-12-30 ~ 2026-01-02');
  });
});

describe('rangePresets', () => {
  it('오늘을 기준으로 여섯 가지를 만든다', () => {
    const presets = rangePresets(limits).map((preset) => [
      preset.label,
      toYmd(preset.range.from),
      toYmd(preset.range.to),
    ]);
    expect(presets).toStrictEqual([
      ['오늘', '2026-11-10', '2026-11-10'],
      ['어제', '2026-11-09', '2026-11-09'],
      ['최근 7일', '2026-11-04', '2026-11-10'],
      ['최근 30일', '2026-10-12', '2026-11-10'],
      ['이번 달', '2026-11-01', '2026-11-10'],
      ['지난달', '2026-10-01', '2026-10-31'],
    ]);
  });

  it('min 앞으로 넘어가는 부분은 자른다', () => {
    const recent30 = rangePresets({ today, min: day(11, 3) })[3];
    expect(recent30?.label).toBe('최근 30일');
    expect(toYmd(recent30?.range.from ?? today)).toBe('2026-11-03');
  });
});

describe('monthWeeks', () => {
  it('일요일에서 시작하는 6주다', () => {
    const weeks = monthWeeks(day(11, 1));
    expect(weeks).toHaveLength(6);
    expect(weeks.every((week) => week.length === 7)).toBe(true);
    expect(toYmd(weeks[0]?.[0] ?? today)).toBe('2026-11-01');
    expect(toYmd(weeks[5]?.[6] ?? today)).toBe('2026-12-12');
  });

  it('1일이 주 중간이면 앞 달 날짜로 채운다', () => {
    const weeks = monthWeeks(day(10, 1));
    expect(toYmd(weeks[0]?.[0] ?? today)).toBe('2026-09-27');
  });
});

describe('긴 기간', () => {
  it('달 단위의 빠른 선택은 켰을 때만 붙고, 같은 날짜의 다음 날부터 오늘까지다', () => {
    expect(rangePresets(limits).map((preset) => preset.label)).not.toContain('최근 3개월');

    const long = rangePresets(limits, true);
    const three = long.find((preset) => preset.label === '최근 3개월');

    expect(long.map((preset) => preset.label).slice(-3)).toStrictEqual([
      '최근 3개월',
      '최근 6개월',
      '최근 12개월',
    ]);
    expect(three === undefined ? '' : toYmd(three.range.from)).toBe('2026-08-11');
    expect(three === undefined ? '' : toYmd(three.range.to)).toBe('2026-11-10');
  });

  it('달 단위로 고른 기간은 날 수 대신 그 이름으로 적는다', () => {
    expect(describeRange({ from: day(8, 11), to: today }, today).note).toBe('최근 3개월');
    expect(describeRange({ from: new Date(2025, 10, 11), to: today }, today).note).toBe(
      '최근 12개월',
    );
    // 하루 어긋나면 달 단위가 아니다.
    expect(describeRange({ from: day(8, 12), to: today }, today).note).toBe('91일');
  });
});

describe('단추에 자리를 잡아 두는 글자', () => {
  it('같은 모양에서 가장 긴 글자다. 넘겨도 단추 폭이 바뀌지 않는다', () => {
    expect(widestLabel({ from: day(9, 12), to: day(10, 11) })).toStrictEqual({
      main: '12월 28일 ~ 12월 28일',
      note: '최근 30일',
    });
    expect(widestLabel({ from: day(11, 7), to: day(11, 7) })).toStrictEqual({
      main: '12월 28일 (목)',
      note: '오늘',
    });
    expect(widestLabel({ from: day(11, 1), to: day(11, 5) }).note).toBe('5일');
  });

  it('달 단위일 수 있는 길이면 달 이름의 폭을 잡아 둔다', () => {
    expect(widestLabel({ from: day(8, 11), to: today }).note).toBe('최근 3개월');
    expect(widestLabel({ from: day(5, 12), to: day(8, 10) }).note).toBe('최근 3개월');
  });

  it('해가 걸친 기간은 적히는 글자 그대로다', () => {
    expect(widestLabel({ from: new Date(2025, 11, 30), to: new Date(2026, 0, 2) }).main).toBe(
      '2025-12-30 ~ 2026-01-02',
    );
  });
});

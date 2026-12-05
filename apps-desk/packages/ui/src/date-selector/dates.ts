import { formatMonthDay } from '../format/time';
import { t } from '../i18n/i18n';

// 날짜 구간. 둘 다 그날 0시이고, 양 끝을 모두 포함한다(서버 API 의 from · to 와 같다).
export interface DateRange {
  readonly from: Date;
  readonly to: Date;
}

const DAY_MS = 86_400_000;
const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토'] as const;

export function startOfDay(date: Date): Date {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate());
}

// 일수를 더한다. 밀리초를 더하지 않는 것은 서머타임이 있는 시간대에서 하루가 24시간이 아닐 수 있어서다.
export function addDays(date: Date, days: number): Date {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate() + days);
}

export function addMonths(date: Date, months: number): Date {
  return new Date(date.getFullYear(), date.getMonth() + months, 1);
}

export function isSameDay(a: Date, b: Date): boolean {
  return (
    a.getFullYear() === b.getFullYear() &&
    a.getMonth() === b.getMonth() &&
    a.getDate() === b.getDate()
  );
}

export function isSameMonth(a: Date, b: Date): boolean {
  return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth();
}

// b 가 a 보다 며칠 뒤인지.
export function diffDays(a: Date, b: Date): number {
  return Math.round((startOfDay(b).getTime() - startOfDay(a).getTime()) / DAY_MS);
}

export function weekdayName(date: Date): string {
  return t(WEEKDAYS[date.getDay()] ?? '');
}

export function weekdayNames(): readonly string[] {
  return WEEKDAYS.map((name) => t(name));
}

// 주소 · API 에 쓰는 모양(2026-11-10).
export function toYmd(date: Date): string {
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${date.getFullYear()}-${month}-${day}`;
}

// 모양이 틀리거나 없는 날짜(2026-02-30)면 null.
export function parseYmd(text: string): Date | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text);
  if (match === null) {
    return null;
  }
  const [year, month, day] = [Number(match[1]), Number(match[2]), Number(match[3])];
  const date = new Date(year, month - 1, day);
  return date.getMonth() === month - 1 && date.getDate() === day ? date : null;
}

export interface DateLimits {
  // 이 날 뒤는 고를 수 없다.
  readonly today: Date;
  // 이 날 앞은 고를 수 없다.
  readonly min?: Date | undefined;
}

export function isSelectable(date: Date, limits: DateLimits): boolean {
  if (diffDays(limits.today, date) > 0) {
    return false;
  }
  return limits.min === undefined || diffDays(limits.min, date) >= 0;
}

function clampDay(date: Date, limits: DateLimits): Date {
  if (diffDays(limits.today, date) > 0) {
    return startOfDay(limits.today);
  }
  if (limits.min !== undefined && diffDays(limits.min, date) < 0) {
    return startOfDay(limits.min);
  }
  return startOfDay(date);
}

// 앞뒤가 바뀐 구간을 바로잡고, 고를 수 없는 날짜를 한도 안으로 당긴다.
export function normalizeRange(a: Date, b: Date, limits: DateLimits): DateRange {
  const [from, to] = diffDays(a, b) >= 0 ? [a, b] : [b, a];
  return { from: clampDay(from, limits), to: clampDay(to, limits) };
}

export function rangeLength(range: DateRange): number {
  return diffDays(range.from, range.to) + 1;
}

export function isInRange(date: Date, range: DateRange): boolean {
  return diffDays(range.from, date) >= 0 && diffDays(date, range.to) >= 0;
}

// 구간을 그 길이만큼 앞(-1)이나 뒤(1)로 옮긴다. 한도를 넘으면 null — 버튼을 꺼야 한다.
export function shiftRange(
  range: DateRange,
  direction: -1 | 1,
  limits: DateLimits,
): DateRange | null {
  const step = rangeLength(range) * direction;
  const next = { from: addDays(range.from, step), to: addDays(range.to, step) };
  return isSelectable(next.from, limits) && isSelectable(next.to, limits) ? next : null;
}

export interface RangeLabel {
  readonly main: string;
  // 오늘 · 어제 · 6일 · 최근 7일처럼 덧붙는 말. 없으면 null.
  readonly note: string | null;
}

function singleDayNote(day: Date, today: Date): string | null {
  const ago = diffDays(day, today);
  if (ago === 0) {
    return t('오늘');
  }
  return ago === 1 ? t('어제') : null;
}

export function describeRange(range: DateRange, today: Date): RangeLabel {
  if (isSameDay(range.from, range.to)) {
    return {
      main: `${formatMonthDay(range.from)} (${weekdayName(range.from)})`,
      note: singleDayNote(range.from, today),
    };
  }
  const length = rangeLength(range);
  const sameYear = range.from.getFullYear() === range.to.getFullYear();
  const recent = isSameDay(range.to, today) && (length === 7 || length === 30);
  // 달 단위로 고른 긴 기간은 날 수 대신 그 이름으로 적는다.
  const months = isSameDay(range.to, today)
    ? LONG_MONTHS.find((count) => isSameDay(range.from, monthsBack(today, count)))
    : undefined;
  const days = recent ? t('최근 {0}일', length) : t('{0}일', length);
  return {
    main: sameYear
      ? `${formatMonthDay(range.from)} ~ ${formatMonthDay(range.to)}`
      : `${toYmd(range.from)} ~ ${toYmd(range.to)}`,
    note: months === undefined ? days : t('최근 {0}개월', months),
  };
}

/*
  단추에 자리를 잡아 두는 글자. 화살표로 넘길 때 "9월 … 30일"과 "10월 … 최근 30일"의 길이가 달라
  단추 폭이 바뀌면 화살표가 손 밑에서 달아난다. 같은 모양에서 가장 긴 글자만큼 미리 벌려 둔다.
*/
export function widestLabel(range: DateRange): { readonly main: string; readonly note: string } {
  const wide = new Date(2000, 11, 28);
  if (isSameDay(range.from, range.to)) {
    return { main: `${formatMonthDay(wide)} (${weekdayName(wide)})`, note: t('오늘') };
  }
  const length = rangeLength(range);
  const sameYear = range.from.getFullYear() === range.to.getFullYear();
  return {
    main: sameYear
      ? `${formatMonthDay(wide)} ~ ${formatMonthDay(wide)}`
      : `${toYmd(range.from)} ~ ${toYmd(range.to)}`,
    note: widestNote(length),
  };
}

const LONG_MONTHS: readonly number[] = [3, 6, 12];

// 달 단위 기간은 달의 길이에 따라 날 수가 조금씩 다르다. 그 길이일 수 있으면 달 이름의 폭을 잡아 둔다.
function widestNote(length: number): string {
  if (length === 7 || length === 30) {
    return t('최근 {0}일', length);
  }
  const months = LONG_MONTHS.find((count) => {
    const days = Math.round(count * 30.44);
    return Math.abs(length - days) <= 3;
  });
  return months === undefined ? t('{0}일', length) : t('최근 {0}개월', months);
}

// 오늘까지 n 달: 같은 날짜의 다음 날부터(11월 10일이면 8월 11일 ~ 11월 10일).
function monthsBack(today: Date, count: number): Date {
  return new Date(today.getFullYear(), today.getMonth() - count, today.getDate() + 1);
}

export interface RangePreset {
  readonly label: string;
  readonly range: DateRange;
}

// 자주 쓰는 기간. 한도 앞으로 넘어가는 부분은 잘린다. long 이면 달 단위의 긴 기간(최근 3 · 6 · 12개월)이 더 붙는다.
export function rangePresets(limits: DateLimits, long = false): readonly RangePreset[] {
  const today = startOfDay(limits.today);
  const thisMonth = new Date(today.getFullYear(), today.getMonth(), 1);
  const lastMonth = addMonths(today, -1);
  const candidates: readonly (readonly [string, Date, Date])[] = [
    [t('오늘'), today, today],
    [t('어제'), addDays(today, -1), addDays(today, -1)],
    [t('최근 7일'), addDays(today, -6), today],
    [t('최근 30일'), addDays(today, -29), today],
    [t('이번 달'), thisMonth, today],
    [t('지난달'), lastMonth, addDays(thisMonth, -1)],
    ...(long
      ? LONG_MONTHS.map(
          (count) => [t('최근 {0}개월', count), monthsBack(today, count), today] as const,
        )
      : []),
  ];
  return candidates.map(([label, from, to]) => ({
    label,
    range: normalizeRange(from, to, limits),
  }));
}

export function isSameRange(a: DateRange, b: DateRange): boolean {
  return isSameDay(a.from, b.from) && isSameDay(a.to, b.to);
}

// 한 달을 일요일에서 시작하는 6주로 편다. 앞뒤 달의 날짜로 빈칸을 채운다 — 달마다 높이가 달라지지 않게.
export function monthWeeks(month: Date): readonly (readonly Date[])[] {
  const first = new Date(month.getFullYear(), month.getMonth(), 1);
  const gridStart = addDays(first, -first.getDay());
  return Array.from({ length: 6 }, (_week, week) =>
    Array.from({ length: 7 }, (_day, day) => addDays(gridStart, week * 7 + day)),
  );
}

// Calendar days in Korea time. Korea keeps UTC+9 all year (no daylight saving), so a fixed offset is exact and needs
// no time-zone database. Days travel as 'YYYY-MM-DD' strings, the form the API uses for visit dates.

const SEOUL_OFFSET_MS = 9 * 3_600_000;
const DAY_MS = 86_400_000;

/** Today (or the day of `at`) in Korea, as 'YYYY-MM-DD'. */
export const seoulDate = (at: Date = new Date()): string =>
  new Date(at.getTime() + SEOUL_OFFSET_MS).toISOString().slice(0, 10);

/** The hour (0-23) of `at` in Korea. */
export const seoulHour = (at: Date = new Date()): number => new Date(at.getTime() + SEOUL_OFFSET_MS).getUTCHours();

const utcMidnight = (ymd: string) => Date.parse(`${ymd}T00:00:00Z`);

export function addDays(ymd: string, days: number): string {
  return new Date(utcMidnight(ymd) + days * DAY_MS).toISOString().slice(0, 10);
}

/** Whole days from `from` to `to` (negative when `to` is earlier). */
export const daysBetween = (from: string, to: string) => Math.round((utcMidnight(to) - utcMidnight(from)) / DAY_MS);

/** True for a real calendar day written as 'YYYY-MM-DD'. */
export function isYmd(s: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(s)) return false;
  const t = utcMidnight(s);
  return !Number.isNaN(t) && new Date(t).toISOString().slice(0, 10) === s;
}

/**
 * A month as calendar weeks, Sunday first: each week has seven cells, 'YYYY-MM-DD' for a day of the month and null
 * for the blanks before the 1st and after the last day. `month` is 1–12.
 */
export function monthGrid(year: number, month: number): (string | null)[][] {
  const first = Date.UTC(year, month - 1, 1);
  const days = new Date(Date.UTC(year, month, 0)).getUTCDate();
  const lead = new Date(first).getUTCDay();
  const cells: (string | null)[] = Array.from({ length: lead }, () => null);
  for (let d = 0; d < days; d += 1) cells.push(new Date(first + d * DAY_MS).toISOString().slice(0, 10));
  while (cells.length % 7 !== 0) cells.push(null);
  const weeks: (string | null)[][] = [];
  for (let i = 0; i < cells.length; i += 7) weeks.push(cells.slice(i, i + 7));
  return weeks;
}

/** The month after (+1) or before (-1) `year`/`month`. */
export function shiftMonth(year: number, month: number, by: number): { year: number; month: number } {
  const i = year * 12 + (month - 1) + by;
  return { year: Math.floor(i / 12), month: (i % 12) + 1 };
}

export type DateLang = 'ko' | 'en';
const locale = (lang: DateLang) => (lang === 'ko' ? 'ko-KR' : 'en-US');

/** "11월 27일 (금)" / "Fri, Nov 27". */
export const dateLabel = (ymd: string, lang: DateLang) =>
  new Intl.DateTimeFormat(locale(lang), {
    month: lang === 'ko' ? 'long' : 'short',
    day: 'numeric',
    weekday: 'short',
    timeZone: 'UTC',
  }).format(utcMidnight(ymd));

/** "오후 2시" / "2 PM". */
export const hourLabel = (hour: number, lang: DateLang) =>
  new Intl.DateTimeFormat(locale(lang), { hour: 'numeric', timeZone: 'UTC' }).format(Date.UTC(2000, 0, 1, hour));

/** Visit day and hour: "11월 27일 (금) 오후 2시" / "Fri, Nov 27, 2 PM". */
export const visitLabel = (ymd: string, hour: number, lang: DateLang) =>
  `${dateLabel(ymd, lang)}${lang === 'ko' ? ' ' : ', '}${hourLabel(hour, lang)}`;

/** Clock time of an instant in Korea: "오후 2:05" / "2:05 PM". */
export const timeLabel = (at: string | Date, lang: DateLang) =>
  new Intl.DateTimeFormat(locale(lang), { hour: 'numeric', minute: '2-digit', timeZone: 'UTC' }).format(
    new Date(at).getTime() + SEOUL_OFFSET_MS,
  );

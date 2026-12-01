import { parseYmd, toYmd } from '@desk/ui';

import type { HistoryRange } from './history-conditions';
import type { DateRange } from '@desk/ui';

// 주소에 적힌 날짜를 읽는다: 하루는 ?date=, 기간은 ?from=&to=. 없거나 모양이 틀리거나 오늘 뒤면 null.
export function rangeFromSearch(search: URLSearchParams, today: string): HistoryRange | null {
  const day = search.get('date');
  const from = day ?? search.get('from');
  const to = day ?? search.get('to');
  if (from === null || to === null || parseYmd(from) === null || parseYmd(to) === null) {
    return null;
  }
  return from <= to && to <= today ? { from, to } : null;
}

// 보는 날짜를 주소에 적는 모양. 오늘 하루면 적지 않는다 — 날이 바뀌면 새 날을 따라가야 해서다.
// 다른 주소 값은 건드리지 않는다.
export function searchWithRange(
  search: URLSearchParams,
  range: HistoryRange,
  today: string,
): URLSearchParams {
  const next = new URLSearchParams(search);
  next.delete('date');
  next.delete('from');
  next.delete('to');
  if (range.from !== range.to) {
    next.set('from', range.from);
    next.set('to', range.to);
  } else if (range.from !== today) {
    next.set('date', range.from);
  }
  return next;
}

// "2026-11-10" 을 PC 달력의 그날 0시로 옮긴다. 날짜 고르기와 요일 계산이 날짜 객체를 쓴다.
export function dateOf(ymd: string): Date {
  const [year = 0, month = 1, day = 1] = ymd.split('-').map(Number);
  return new Date(year, month - 1, day);
}

export function toDateRange(range: HistoryRange): DateRange {
  return { from: dateOf(range.from), to: dateOf(range.to) };
}

export function toHistoryRange(range: DateRange): HistoryRange {
  return { from: toYmd(range.from), to: toYmd(range.to) };
}

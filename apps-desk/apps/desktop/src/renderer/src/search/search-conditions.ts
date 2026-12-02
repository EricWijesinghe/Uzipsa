import type { BrandFilter } from '../history/history-conditions';
import type { CallSearchParams } from '@desk/api';

// 찾을 기간: 오늘까지 7일 · 30일, 또는 전체.
export type SearchPeriod = '7d' | '30d' | 'all';

export interface SearchFilters {
  // 내가 받은 전화만.
  readonly mine: boolean;
  readonly brand: BrandFilter;
  readonly regionId: string | null;
  readonly inflowSourceId: number | null;
  readonly answeredByUserId: string | null;
}

export const NO_SEARCH_FILTERS: SearchFilters = {
  mine: false,
  brand: null,
  regionId: null,
  inflowSourceId: null,
  answeredByUserId: null,
};

export interface SearchConditions {
  // 찾는 글자(번호의 일부나 메모의 글자). 비어 있으면 최근 고객을 본다.
  readonly q: string;
  // 이 번호와 정확히 같은 통화만 본다("이 번호 기록").
  readonly callerNumber: string | null;
  readonly period: SearchPeriod;
  readonly filters: SearchFilters;
  // 0 부터 센다.
  readonly page: number;
}

// 서버가 한 번에 주는 번호 묶음의 수.
export const SEARCH_PAGE_SIZE = 50;
// 서버가 한 번호의 통화를 이만큼까지 준다. 더 있으면 잘린 것이다.
export const GROUP_CALLS_MAX = 50;

const PERIOD_DAYS: Readonly<Record<Exclude<SearchPeriod, 'all'>, number>> = { '7d': 7, '30d': 30 };

// "2026-11-10" 에서 며칠 앞의 날짜. 달력 계산만 하므로 시간대와 상관없다.
function daysBefore(day: string, days: number): string {
  const date = new Date(`${day}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() - days);
  return date.toISOString().slice(0, 10);
}

// 서버에 묻는 모양. 거르지 않는 조건은 싣지 않는다. today 는 서버 달력의 오늘이다.
export function searchRequestOf(conditions: SearchConditions, today: string): CallSearchParams {
  const { filters, period } = conditions;
  const q = conditions.q.trim();
  return {
    q: q === '' ? undefined : q,
    callerNumber: conditions.callerNumber ?? undefined,
    // 오늘을 넣어 센다: 7일이면 엿새 전부터 오늘까지.
    from: period === 'all' ? undefined : daysBefore(today, PERIOD_DAYS[period] - 1),
    to: period === 'all' ? undefined : today,
    mine: filters.mine ? true : undefined,
    brandId: typeof filters.brand === 'number' ? filters.brand : undefined,
    unbranded: filters.brand === 'none' ? true : undefined,
    regionId: filters.regionId ?? undefined,
    inflowSourceId: filters.inflowSourceId ?? undefined,
    answeredByUserId: filters.answeredByUserId ?? undefined,
    page: conditions.page,
    size: SEARCH_PAGE_SIZE,
  };
}

// 묶음을 가리키는 이름. 번호를 숨긴 통화의 묶음은 빈 글자다.
export function groupKeyOf(callerNumber: string | null): string {
  return callerNumber ?? '';
}

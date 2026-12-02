import type { CallSearchParams, CallStatus } from '@desk/api';

// 볼 기간. "2026-11-10" 모양이고 양 끝을 포함한다. 서버 달력의 날짜다.
export interface HistoryRange {
  readonly from: string;
  readonly to: string;
}

// 브랜드로 거르기. 'none' 은 브랜드 미확인 통화만.
export type BrandFilter = number | 'none' | null;

export interface HistoryFilters {
  readonly status: CallStatus | null;
  // 내가 받은 전화만.
  readonly mine: boolean;
  readonly brand: BrandFilter;
  readonly regionId: string | null;
  readonly inflowSourceId: number | null;
  readonly answeredByUserId: string | null;
  // 번호나 메모의 글자.
  readonly query: string;
}

export const NO_FILTERS: HistoryFilters = {
  status: null,
  mine: false,
  brand: null,
  regionId: null,
  inflowSourceId: null,
  answeredByUserId: null,
  query: '',
};

export const HISTORY_PAGE_SIZE = 50;

// 서버에 묻는 모양. 거르지 않는 조건은 싣지 않는다.
export function requestOf(
  range: HistoryRange,
  filters: HistoryFilters,
  page: number,
): CallSearchParams {
  const query = filters.query.trim();
  return {
    from: range.from,
    to: range.to,
    status: filters.status ?? undefined,
    mine: filters.mine ? true : undefined,
    brandId: typeof filters.brand === 'number' ? filters.brand : undefined,
    unbranded: filters.brand === 'none' ? true : undefined,
    regionId: filters.regionId ?? undefined,
    inflowSourceId: filters.inflowSourceId ?? undefined,
    answeredByUserId: filters.answeredByUserId ?? undefined,
    q: query === '' ? undefined : query,
    page,
    size: HISTORY_PAGE_SIZE,
  };
}

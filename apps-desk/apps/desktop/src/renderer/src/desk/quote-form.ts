import type { CallTab } from './call-tabs-store';
import type { HousingType, PropertyCondition, Quote } from '@desk/api';

// 견적을 낼 조합. 유입 경로는 없을 수 있다("없음").
export interface QuoteCombo {
  readonly regionId: string | null;
  readonly brandId: number | null;
  readonly inflowSourceId: number | null;
}

// 보고 있는 통화의 조합. 통화에 지역과 브랜드가 둘 다 있을 때만 있다.
// 이름은 그 지역 · 브랜드가 고를 목록에 없을 때(꺼 둔 것) 보이려고 같이 쥔다.
export interface QuoteBasis {
  readonly regionId: string;
  readonly regionName: string | null;
  readonly brandId: number;
  readonly brandName: string | null;
  readonly inflowSourceId: number | null;
  readonly inflowSourceName: string | null;
  readonly callerNumber: string | null;
}

// empty: 조건이 덜 찼다(평수가 비었거나 범위 밖 · 지역이나 브랜드가 없음). loading: 처음 받아 오는 중.
// failed: 받아 오지 못했다 — 스스로 다시 받아 온다.
export type QuoteResult =
  | { readonly kind: 'empty' | 'loading' | 'failed' }
  | { readonly kind: 'ready'; readonly quote: Quote };

export const QUOTE_MIN_PYEONG = 1;
export const QUOTE_MAX_PYEONG = 10_000;
// 새 통화의 견적은 이 평수에서 시작한다.
export const QUOTE_FIRST_PYEONG = 32;

export const NO_COMBO: QuoteCombo = { regionId: null, brandId: null, inflowSourceId: null };

// 통화 탭 하나의 견적 조건. 탭마다 따로 쥔다 — 앞 손님에게 넣은 평수가 새 손님에게 남지 않는다.
export interface QuoteForm {
  // 상담사가 고른 조합. null 이면 통화의 조합을 따른다.
  choice: QuoteCombo | null;
  // 조합을 상담사가 직접 골랐는가. 통화에 조합이 없어 보던 것을 이어 받았을 뿐이면 거짓이다 —
  // 그때는 통화에 조합이 생기면(브랜드를 정하면) 통화 쪽을 따른다.
  touched: boolean;
  pyeong: number | null;
  condition: PropertyCondition;
  housingType: HousingType;
  // 마지막으로 받은 견적. 조건을 바꿔 다시 받아 오는 동안에도 이것을 보인다.
  quote: Quote | null;
  // 견적을 받은 조건과, 받지 못한 조건.
  loaded: string | null;
  failed: string | null;
}

export interface QuoteRequest {
  readonly regionId: string;
  readonly brandId: number;
  readonly inflowSourceId: number | undefined;
  readonly pyeong: number;
  readonly condition: PropertyCondition;
  readonly housingType: HousingType;
}

// 처음 보는 통화의 조건. choice 가 null 이면 통화의 조합을 따른다.
export function newQuoteForm(choice: QuoteCombo | null): QuoteForm {
  return {
    choice,
    touched: false,
    pyeong: QUOTE_FIRST_PYEONG,
    condition: 'NEW_BUILD',
    housingType: 'APARTMENT',
    quote: null,
    loaded: null,
    failed: null,
  };
}

export function basisOf(tab: CallTab | undefined): QuoteBasis | null {
  if (tab === undefined) {
    return null;
  }
  const call = tab.kind === 'live' ? tab.mine.card : (tab.detail ?? tab.summary);
  const regionId = call?.regionId ?? null;
  const brandId = call?.brandId ?? null;
  if (call === null || regionId === null || brandId === null) {
    return null;
  }
  return {
    regionId,
    regionName: call.regionName,
    brandId,
    brandName: call.brandName,
    inflowSourceId: call.inflowSourceId,
    inflowSourceName: call.inflowSourceName,
    callerNumber: call.callerNumber,
  };
}

function isPyeong(value: number | null): value is number {
  return (
    value !== null &&
    Number.isInteger(value) &&
    value >= QUOTE_MIN_PYEONG &&
    value <= QUOTE_MAX_PYEONG
  );
}

// 서버에 물을 수 있는 조건이면 그 요청을, 덜 찼으면 null 을 준다.
export function requestOf(combo: QuoteCombo, form: QuoteForm): QuoteRequest | null {
  const { pyeong } = form;
  if (combo.regionId === null || combo.brandId === null || !isPyeong(pyeong)) {
    return null;
  }
  return {
    regionId: combo.regionId,
    brandId: combo.brandId,
    inflowSourceId: combo.inflowSourceId ?? undefined,
    pyeong,
    condition: form.condition,
    housingType: form.housingType,
  };
}

// asked 는 지금 조건을 적은 것이다(덜 찼으면 null).
export function resultOf(form: QuoteForm, asked: string | null): QuoteResult {
  if (asked === null) {
    return { kind: 'empty' };
  }
  if (form.failed === asked) {
    return { kind: 'failed' };
  }
  return form.quote === null ? { kind: 'loading' } : { kind: 'ready', quote: form.quote };
}

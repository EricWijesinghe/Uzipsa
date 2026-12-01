import { z } from 'zod';

import { integer } from './primitives';

export const PROPERTY_CONDITIONS = ['NEW_BUILD', 'OCCUPIED'] as const;
export const propertyConditionSchema = z.enum(PROPERTY_CONDITIONS);
export type PropertyCondition = z.infer<typeof propertyConditionSchema>;

export const HOUSING_TYPES = ['APARTMENT', 'VILLA', 'DETACHED_HOUSE', 'COMMERCIAL'] as const;
export const housingTypeSchema = z.enum(HOUSING_TYPES);
export type HousingType = z.infer<typeof housingTypeSchema>;

// 견적 조건의 이름. 서버는 견적 결과에만 이름을 실어 주므로, 조건을 고르는 단추에는 이것을 쓴다.
// 서버의 이름과 같아야 한다(계약 테스트가 서버 소스와 맞춰 본다).
export const PROPERTY_CONDITION_LABELS: Readonly<Record<PropertyCondition, string>> = {
  NEW_BUILD: '신축 입주',
  OCCUPIED: '거주 중 · 이사 청소',
};
export const HOUSING_TYPE_LABELS: Readonly<Record<HousingType, string>> = {
  APARTMENT: '아파트',
  VILLA: '빌라 · 연립',
  DETACHED_HOUSE: '단독주택',
  COMMERCIAL: '상가 · 사무실',
};

// 산출 내역은 화면이 이 숫자들로 조립한다:
// "{평수}평 × 평당 {tierPricePerPyeong}(기본 {pricePerPyeong} × 구간 {tierMultiplier}) = {areaAmount},
//  보정 × {conditionMultiplier} × {housingTypeMultiplier} = {total}". tierMaxPyeong 이 null 이면 상한 없는 마지막 구간이다.
export const quoteBreakdownSchema = z.object({
  brandId: integer,
  brandName: z.string(),
  regionId: z.string(),
  regionName: z.string(),
  inflowSourceId: integer.nullable(),
  inflowSourceName: z.string().nullable(),
  pricePerPyeong: integer,
  tierMaxPyeong: integer.nullable(),
  tierMultiplier: z.number(),
  tierPricePerPyeong: integer,
  areaAmount: integer,
  condition: propertyConditionSchema,
  conditionLabel: z.string(),
  conditionMultiplier: z.number(),
  housingType: housingTypeSchema,
  housingTypeLabel: z.string(),
  housingTypeMultiplier: z.number(),
  total: integer,
  rangeMin: integer,
  rangeMax: integer,
});
export type QuoteBreakdown = z.infer<typeof quoteBreakdownSchema>;

// 같은 지역의 다른 브랜드 · 유입 경로 조합을 같은 평수 · 조건으로 계산한 칸. current 가 지금 고른 조합이다.
export const quoteMatrixCellSchema = z.object({
  brandId: integer,
  brandName: z.string(),
  inflowSourceId: integer.nullable(),
  inflowSourceName: z.string().nullable(),
  pricePerPyeong: integer,
  tierPricePerPyeong: integer,
  total: integer,
  current: z.boolean(),
});
export type QuoteMatrixCell = z.infer<typeof quoteMatrixCellSchema>;

// quote 가 null 이면 그 조합의 가격 정책이 없는 것이고 unavailableCode 에 사유가 있다. matrix 는 그래도 온다.
export const quoteSchema = z.object({
  brandId: integer,
  regionId: z.string(),
  inflowSourceId: integer.nullable(),
  pyeong: integer,
  condition: propertyConditionSchema,
  housingType: housingTypeSchema,
  quote: quoteBreakdownSchema.nullable(),
  unavailableCode: z.string().nullable(),
  unavailableMessage: z.string().nullable(),
  matrix: z.array(quoteMatrixCellSchema),
});
export type Quote = z.infer<typeof quoteSchema>;

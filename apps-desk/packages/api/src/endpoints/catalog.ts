import { z } from 'zod';

import { brandSchema, inflowSourceSchema, quickTagSchema, regionSchema } from '../schema/catalog';
import { quoteSchema } from '../schema/quote';
import { userSummarySchema } from '../schema/user';

import type { CallOptions, HttpClient } from '../http/client';
import type { Brand, InflowSource, QuickTag, Region } from '../schema/catalog';
import type { HousingType, PropertyCondition, Quote } from '../schema/quote';
import type { UserSummary } from '../schema/user';

export interface QuoteParams {
  readonly brandId: number;
  readonly regionId: string;
  // 비우면 "유입 경로 없음" 행으로 계산한다.
  readonly inflowSourceId?: number | undefined;
  // 1 ~ 10000.
  readonly pyeong: number;
  readonly condition: PropertyCondition;
  readonly housingType: HousingType;
}

// 상담사가 쓰는 기준 정보와 견적.
export interface CatalogApi {
  // 켜진 것만 온다.
  readonly brands: (options?: CallOptions) => Promise<Brand[]>;
  readonly regions: (options?: CallOptions) => Promise<Region[]>;
  readonly inflowSources: (options?: CallOptions) => Promise<InflowSource[]>;
  // 메모의 빠른 태그. 관리자가 정한 순서대로 온다. 관리자 화면도 이 목록을 읽는다.
  readonly quickTags: (options?: CallOptions) => Promise<QuickTag[]>;
  // 받은 사람으로 고를 수 있는 사람들(상담사 · 관리자). 승인 대기 · 거절된 사람은 없다.
  readonly users: (options?: CallOptions) => Promise<UserSummary[]>;
  readonly quote: (params: QuoteParams, options?: CallOptions) => Promise<Quote>;
}

const brandsSchema = z.array(brandSchema);
const regionsSchema = z.array(regionSchema);
const inflowSourcesSchema = z.array(inflowSourceSchema);
const quickTagsSchema = z.array(quickTagSchema);
const usersSchema = z.array(userSummarySchema);

export function createCatalogApi(http: HttpClient): CatalogApi {
  return {
    brands: async (options) => http.get('/v1/desk/brands', brandsSchema, options),
    regions: async (options) => http.get('/v1/desk/regions', regionsSchema, options),
    inflowSources: async (options) =>
      http.get('/v1/desk/inflow-sources', inflowSourcesSchema, options),
    quickTags: async (options) => http.get('/v1/desk/quick-tags', quickTagsSchema, options),
    users: async (options) => http.get('/v1/desk/users', usersSchema, options),
    quote: async (params, options) =>
      http.get('/v1/desk/quote', quoteSchema, { query: params, ...options }),
  };
}

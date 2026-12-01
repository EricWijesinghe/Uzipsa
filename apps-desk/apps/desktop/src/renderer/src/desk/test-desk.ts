import { json, serverResponses, success } from '@desk/api/testing';

import { LIVE, setUpLive } from '../live/test-live-store';
import { BRANDS, createTestApp, REGIONS } from '../test-app';

import { createDeskStores } from './desk-stores';

import type { LiveFixture } from '../live/test-live-store';
import type { TestApp } from '../test-app';
import type { DeskStores } from './desk-context';

export const CALLS = '/v1/desk/calls';
export const BRAND_LIST = '/v1/desk/brands';
export const USER_LIST = '/v1/desk/users';
export const REGION_LIST = '/v1/desk/regions';
export const INFLOW_SOURCE_LIST = '/v1/desk/inflow-sources';
export const QUICK_TAG_LIST = '/v1/desk/quick-tags';
export const QUOTES = '/v1/desk/quote';

// 오늘 들어온 전화 견본의 두 통: 김상담이 받은 101, 번호를 숨긴 부재중 103.
export const TWO_CALLS = serverResponses.calls.data.content;

export interface DeskFixture extends LiveFixture, DeskStores {}

// 서버가 주는 한 쪽. 여러 쪽으로 나눠 줄 때는 몇 쪽 가운데 몇 번째인지 적는다.
export function pageOf(content: readonly unknown[], index = 0, totalPages = 1): unknown {
  return {
    currentPage: index,
    totalPages,
    totalElements: content.length,
    size: 100,
    first: index === 0,
    last: index >= totalPages - 1,
    hasNext: index < totalPages - 1,
    hasPrevious: index > 0,
    content,
  };
}

// 화면 없이 로그인 상태 · 실시간 연결 · 상담 화면의 저장소만 엮은 앱. 아직 켜지 않았다.
// 오늘 들어온 전화는 없고, 실시간 목록은 넘겨준 것으로 답한다.
export function setUpDesk(snapshot?: unknown): DeskFixture {
  const fixture = setUpLive();
  fixture.server.on('GET', CALLS, () => success(pageOf([])));
  fixture.server.on('GET', BRAND_LIST, () => success(BRANDS));
  fixture.server.on('GET', USER_LIST, () => json(200, serverResponses.users));
  fixture.server.on('GET', REGION_LIST, () => success(REGIONS));
  fixture.server.on('GET', INFLOW_SOURCE_LIST, () => json(200, serverResponses.inflowSources));
  fixture.server.on('GET', QUICK_TAG_LIST, () => json(200, serverResponses.quickTags));
  fixture.server.on('GET', QUOTES, () => json(200, serverResponses.quote));
  if (snapshot !== undefined) {
    fixture.server.on('GET', LIVE, () => success(snapshot));
  }
  const stores = { api: fixture.api, auth: fixture.auth, live: fixture.live };
  return { ...fixture, ...createDeskStores(stores) };
}

export interface DeskAppOptions {
  readonly path?: string;
  // 오늘 들어온 전화. 넣지 않으면 견본의 두 통이다.
  readonly calls?: readonly unknown[];
  // 켤 때 받는 실시간 목록. 넣지 않으면 울리는 통화가 없다.
  readonly snapshot?: unknown;
}

// 화면까지 있는 앱. 김상담이 로그인돼 있는 PC 다. 그려서 켜는 것은 테스트가 한다.
export function setUpDeskApp(options: DeskAppOptions = {}): TestApp {
  const app = createTestApp({ path: options.path ?? '/' });
  app.server.on('GET', CALLS, () => success(pageOf(options.calls ?? TWO_CALLS)));
  if (options.snapshot !== undefined) {
    app.server.on('GET', LIVE, () => success(options.snapshot));
  }
  return app;
}

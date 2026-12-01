import { serverResponses, success } from '@desk/api/testing';

import { setUpDesk } from '../desk/test-desk';
import { found } from '../history/test-history';
import { createTestApp } from '../test-app';

import { createSearchStore } from './search-store';

import type { DeskFixture } from '../desk/test-desk';
import type { TestApp } from '../test-app';
import type { SearchStore } from './search-store';
import type { FakeServer, Responder } from '@desk/api/testing';

export const BY_CALLER = '/v1/desk/calls/by-caller';
// 검색 견본의 두 묶음: 010-1234-5678(전체 3건 가운데 1건이 맞음, 메모 있음)과 번호를 숨긴 통화의 묶음.
export const TWO_GROUPS = serverResponses.callsByCaller.data.content;

function pick<Item>(list: readonly Item[], index: number): Item {
  const item = list[index];
  if (item === undefined) {
    throw new Error('견본에 그것이 없다');
  }
  return item;
}

export const KNOWN_GROUP = pick(TWO_GROUPS, 0);
export const HIDDEN_GROUP = pick(TWO_GROUPS, 1);
// 010-1234-5678 묶음의 한 통(101, 김상담이 받음, 메모 있음).
export const KNOWN_CALL = pick<(typeof KNOWN_GROUP.calls)[number]>(KNOWN_GROUP.calls, 0);

// 검색이 서버에 물은 조건들.
export function searchRequests(server: FakeServer): Record<string, string>[] {
  return server.requests
    .filter((request) => request.path === BY_CALLER)
    .map((request) => Object.fromEntries(request.query));
}

export interface SearchFixture extends DeskFixture {
  readonly search: SearchStore;
}

// 화면 없이 로그인 상태 · 실시간 연결 · 메모 저장소 · 검색 저장소만 엮은 앱. 아직 켜지 않았다.
// 서버는 어떤 조건으로 물어도 견본의 두 묶음으로 답한다.
export function setUpSearch(snapshot?: unknown): SearchFixture {
  const fixture = setUpDesk(snapshot);
  fixture.server.on('GET', BY_CALLER, () => success(found(TWO_GROUPS)));
  const search = createSearchStore({
    api: fixture.api,
    auth: fixture.auth,
    live: fixture.live,
    memos: fixture.memos,
  });
  return { ...fixture, search };
}

export interface WatchedSearch extends SearchFixture {
  // 검색 화면을 떠난다.
  readonly leave: () => void;
}

// 김상담이 로그인해 있고 검색 화면이 떠 있는 앱. 최근 고객까지 받았다.
// settle 은 가짜 시계를 한 박자 돌려 응답이 반영되게 하는 함수다.
export async function watchSearch(
  settle: () => Promise<void>,
  snapshot?: unknown,
): Promise<WatchedSearch> {
  const fixture = setUpSearch(snapshot);
  await fixture.auth.start();
  await settle();
  const leave = fixture.search.watch();
  await settle();
  return { ...fixture, leave };
}

export interface SearchAppOptions {
  // 처음 여는 주소. 넣지 않으면 왼쪽 메뉴로 들어온 검색이다.
  readonly path?: string | undefined;
  // 검색이 물을 때의 답. 넣지 않으면 견본의 두 묶음이다.
  readonly answer?: Responder | undefined;
}

// 화면까지 있는 앱. 김상담이 로그인돼 있는 PC 다. 그려서 켜는 것은 테스트가 한다.
export function setUpSearchApp(options: SearchAppOptions = {}): TestApp {
  const app = createTestApp({ path: options.path ?? '/search' });
  app.server.on('GET', BY_CALLER, options.answer ?? (() => success(found(TWO_GROUPS))));
  return app;
}

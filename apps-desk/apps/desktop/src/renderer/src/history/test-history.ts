import { json, serverResponses, success } from '@desk/api/testing';

import { CALLS, pageOf, setUpDesk, TWO_CALLS } from '../desk/test-desk';
import { LIVE, setUpLive } from '../live/test-live-store';
import { createTestApp } from '../test-app';

import { HISTORY_PAGE_SIZE } from './history-conditions';
import { createHistoryStore } from './history-store';
import { createHistoryStores } from './history-stores';

import type { MemoStore } from '../desk/memo-store';
import type { LiveFixture } from '../live/test-live-store';
import type { TestApp } from '../test-app';
import type { HistoryDetailStore } from './history-detail-store';
import type { HistoryStore } from './history-store';
import type { FakeServer, RecordedRequest, Responder } from '@desk/api/testing';

export interface FoundOptions {
  // 몇 번째 쪽인지(0 부터).
  readonly page?: number;
  // 조건에 맞는 통화 전체 수. 넣지 않으면 이 쪽에 든 것이 전부다.
  readonly total?: number;
}

// 서버가 주는 수신 기록 한 쪽.
export function found(content: readonly unknown[], options: FoundOptions = {}): unknown {
  const page = options.page ?? 0;
  const total = options.total ?? content.length;
  const totalPages = Math.ceil(total / HISTORY_PAGE_SIZE);
  return {
    currentPage: page,
    totalPages,
    totalElements: total,
    size: HISTORY_PAGE_SIZE,
    first: page === 0,
    last: page >= totalPages - 1,
    hasNext: page < totalPages - 1,
    hasPrevious: page > 0,
    content,
  };
}

// 상담 화면의 "오늘 들어온 전화"도 같은 주소를 부른다. 한 번에 받는 건수로 수신 기록의 요청을 가려낸다.
export function isHistoryRequest(request: RecordedRequest): boolean {
  return request.path === CALLS && request.query.get('size') === String(HISTORY_PAGE_SIZE);
}

// 수신 기록이 서버에 물은 조건들.
export function historyRequests(server: FakeServer): Record<string, string>[] {
  return server.requests
    .filter(isHistoryRequest)
    .map((request) => Object.fromEntries(request.query));
}

export interface HistoryFixture extends LiveFixture {
  readonly history: HistoryStore;
}

// 화면 없이 로그인 상태 · 실시간 연결 · 수신 기록 저장소만 엮은 앱. 아직 켜지 않았다.
// 서버는 어떤 조건으로 물어도 견본의 두 통으로 답한다.
export function setUpHistory(snapshot?: unknown): HistoryFixture {
  const fixture = setUpLive();
  fixture.server.on('GET', CALLS, () => success(found(TWO_CALLS)));
  if (snapshot !== undefined) {
    fixture.server.on('GET', LIVE, () => success(snapshot));
  }
  const history = createHistoryStore({
    api: fixture.api,
    auth: fixture.auth,
    live: fixture.live,
  });
  return { ...fixture, history };
}

export const DETAIL_101 = '/v1/desk/calls/101';
export const DETAIL_103 = '/v1/desk/calls/103';
// 견본의 두 통의 상세: 김상담이 받은 101(메모 있음)과, 번호를 숨기고 건 부재중 103.
export const ANSWERED_DETAIL = serverResponses.callDetail.data;
export const MISSED_DETAIL = { ...serverResponses.callDetailBare.data, status: 'MISSED' };

export interface HistoryDetailFixture extends HistoryFixture {
  readonly detail: HistoryDetailStore;
  readonly memos: MemoStore;
}

// 화면 없이 수신 기록의 저장소 둘(목록 · 고른 통화)과 메모 저장소까지 엮은 앱. 아직 켜지 않았다.
// 목록은 견본의 두 통, 상세도 그 두 통의 것으로 답한다.
export function setUpHistoryDetail(snapshot?: unknown): HistoryDetailFixture {
  const fixture = setUpDesk(snapshot);
  fixture.server.on('GET', CALLS, (request) =>
    isHistoryRequest(request) ? success(found(TWO_CALLS)) : success(pageOf([])),
  );
  fixture.server.on('GET', DETAIL_101, () => json(200, serverResponses.callDetail));
  fixture.server.on('GET', DETAIL_103, () => success(MISSED_DETAIL));
  const stores = createHistoryStores({
    api: fixture.api,
    auth: fixture.auth,
    live: fixture.live,
    memos: fixture.memos,
  });
  return { ...fixture, history: stores.list, detail: stores.detail };
}

export interface WatchedHistoryDetail extends HistoryDetailFixture {
  // 수신 기록 화면을 떠난다.
  readonly leave: () => void;
}

// 김상담이 로그인해 있고 수신 기록 화면이 떠 있는 앱. 목록까지 받았다.
// settle 은 가짜 시계를 한 박자 돌려 응답이 반영되게 하는 함수다.
export async function watchHistoryDetail(
  settle: () => Promise<void>,
  snapshot?: unknown,
): Promise<WatchedHistoryDetail> {
  const fixture = setUpHistoryDetail(snapshot);
  await fixture.auth.start();
  await settle();
  const leaveList = fixture.history.watch();
  const leaveDetail = fixture.detail.watch();
  await settle();
  return {
    ...fixture,
    leave: () => {
      leaveList();
      leaveDetail();
    },
  };
}

// 응답을 테스트가 원할 때 보내는 서버 자리. 요청마다 answer 를 하나씩 쌓는다.
export interface HeldAnswers {
  readonly responder: () => Promise<Response>;
  // 가장 오래 기다린 요청에 답한다.
  readonly answer: (response: Response) => void;
}

export function holdAnswers(): HeldAnswers {
  const pending: ((response: Response) => void)[] = [];
  return {
    responder: async () =>
      new Promise<Response>((resolve) => {
        pending.push(resolve);
      }),
    answer: (response) => {
      pending.shift()?.(response);
    },
  };
}

export interface HistoryAppOptions {
  // 처음 여는 주소. 넣지 않으면 왼쪽 메뉴로 들어온 수신 기록이다.
  readonly path?: string | undefined;
  // 수신 기록이 물을 때의 답. 넣지 않으면 견본의 두 통이다.
  readonly answer?: Responder | undefined;
}

// 화면까지 있는 앱. 김상담이 로그인돼 있는 PC 다. 그려서 켜는 것은 테스트가 한다.
// 상담 화면의 "오늘 들어온 전화"에는 한 통도 없다고 답한다.
export function setUpHistoryApp(options: HistoryAppOptions = {}): TestApp {
  const app = createTestApp({ path: options.path ?? '/history' });
  const answer = options.answer ?? (() => success(found(TWO_CALLS)));
  app.server.on('GET', CALLS, async (request) =>
    isHistoryRequest(request) ? answer(request) : success(pageOf([])),
  );
  app.server.on('GET', DETAIL_101, () => json(200, serverResponses.callDetail));
  app.server.on('GET', DETAIL_103, () => success(MISSED_DETAIL));
  return app;
}

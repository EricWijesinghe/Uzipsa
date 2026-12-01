import { toServerDate } from '@desk/api';

import { groupKeyOf, NO_SEARCH_FILTERS, searchRequestOf } from './search-conditions';

import type { AuthStore } from '../app/auth-store';
import type { MemoStore } from '../desk/memo-store';
import type { LiveStore } from '../live/live-store';
import type { SearchConditions, SearchFilters, SearchPeriod } from './search-conditions';
import type { Api, CallerGroup, CallSearchParams, CallSummary } from '@desk/api';

export interface SearchState extends SearchConditions {
  // loading: 아직 한 번도 못 받았다. failed: 지금 조건으로 받아 오지 못했다.
  readonly status: 'loading' | 'ready' | 'failed';
  // 고객 번호별 묶음. 마지막 통화가 최근인 번호부터다.
  readonly groups: readonly CallerGroup[];
  // 조건에 맞는 번호 전체 수와 쪽 수.
  readonly total: number;
  readonly totalPages: number;
  // 고른 묶음(번호, 번호를 숨긴 묶음은 빈 글자). 고르지 않았으면 null 이고 오른쪽 칸이 닫혀 있다.
  readonly selected: string | null;
}

export interface SearchQuery {
  readonly q: string;
  readonly callerNumber: string | null;
}

export interface SearchStore {
  readonly getState: () => SearchState;
  readonly subscribe: (listener: () => void) => () => void;
  // 찾는 글자와 번호 조건을 바꾼다. 무엇으로든 찾은 것이면 결과가 왔을 때 첫 번호를 고른다.
  readonly search: (query: SearchQuery) => void;
  // 번호 조건만 바꾼다("이 번호만 보기" · 조건 지우기). 고른 번호는 그대로 둔다.
  readonly setCallerNumber: (callerNumber: string | null) => void;
  readonly setPeriod: (period: SearchPeriod) => void;
  readonly setFilters: (changes: Partial<SearchFilters>) => void;
  readonly setPage: (page: number) => void;
  // 지금 조건으로 다시 받는다("다시 불러오기").
  readonly reload: () => void;
  readonly select: (key: string | null) => void;
  // 결과에 있는 통화의 메모를 바꿔 적는다. 다시 받지는 않는다.
  readonly patchMemo: (callId: number, memo: string | null) => void;
  // 검색 화면이 떠 있는 동안만 받아 온다. 돌려주는 함수를 부르면 그만 본다.
  readonly watch: () => () => void;
}

export interface SearchStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
  // 메모가 저장되면 결과의 그 통화에 옮겨 적는다.
  readonly memos: MemoStore;
}

const START: SearchConditions = {
  q: '',
  callerNumber: null,
  period: '30d',
  filters: NO_SEARCH_FILTERS,
  page: 0,
};

function withMemo(group: CallerGroup, callId: number, memo: string | null): CallerGroup {
  // 같은 글이면 그대로 둔다 — 듣는 쪽에 알릴 것이 없다.
  if (!group.calls.some((call) => call.callId === callId && call.memo !== memo)) {
    return group;
  }
  const calls: CallSummary[] = group.calls.map((call) =>
    call.callId === callId ? { ...call, memo } : call,
  );
  return { ...group, calls };
}

// 검색의 조건과 받아 온 결과, 고른 번호를 쥐고 있는다. 다른 화면에 갔다 와도 보던 검색이 남도록 화면 밖에 둔다.
// 찾는 일은 서버가 한다. 화면에 들어올 때마다 다시 받는다 — 다른 화면에서 메모를 고쳤거나 새 통화가 왔을 수 있다.
export function createSearchStore(options: SearchStoreOptions): SearchStore {
  const { api, auth, live, memos } = options;
  const listeners = new Set<() => void>();
  let conditions = START;
  let groups: readonly CallerGroup[] = [];
  let total = 0;
  let totalPages = 0;
  let selected: string | null = null;
  // 한 번이라도 받았는가. 받은 뒤에는 조건을 바꿔 다시 받아 오는 동안에도 앞의 결과를 보인다.
  let received = false;
  // 지금 쥐고 있는 결과를 받은 조건과, 받지 못한 조건.
  let loaded: string | null = null;
  let failed: string | null = null;
  let loading: { readonly asked: string; readonly abort: AbortController } | null = null;
  // 결과가 오면 첫 번호를 고를 것인가. 찾는 글자나 번호 조건을 새로 넣었을 때다.
  let pickFirst = false;
  let watchers = 0;
  let state: SearchState;
  let version = 0;
  let signature = '';

  function request(): CallSearchParams {
    return searchRequestOf(conditions, toServerDate(live.now()));
  }

  function statusOf(asked: string): SearchState['status'] {
    if (failed === asked) {
      return 'failed';
    }
    return received ? 'ready' : 'loading';
  }

  function publish(asked: string): void {
    const status = statusOf(asked);
    const next: SearchState = { ...conditions, status, groups, total, totalPages, selected };
    const nextSignature = JSON.stringify([conditions, status, selected, version]);
    if (nextSignature !== signature) {
      signature = nextSignature;
      state = next;
      for (const listener of listeners) {
        listener();
      }
    }
  }

  function stopLoading(): void {
    loading?.abort.abort();
    loading = null;
  }

  // 쥔 결과가 지금 조건의 것일 때 고른 번호를 맞춘다: 새로 찾은 것이면 첫 번호를 고르고,
  // 고른 번호가 결과에 없으면 닫는다(오른쪽 칸은 결과에 있는 묶음을 보이는 것이라 보일 것이 없다).
  function settleSelection(): void {
    if (pickFirst) {
      pickFirst = false;
      const [first] = groups;
      selected = first === undefined ? null : groupKeyOf(first.callerNumber);
    } else if (!groups.some((group) => groupKeyOf(group.callerNumber) === selected)) {
      selected = null;
    }
  }

  async function load(params: CallSearchParams, asked: string): Promise<void> {
    stopLoading();
    const mine = { asked, abort: new AbortController() };
    loading = mine;
    const found = await api.calls
      .listByCaller(params, { signal: mine.abort.signal })
      .catch(() => null);
    // 그 사이 다른 조건으로 다시 받기 시작했거나 화면에서 사라졌으면 이 답은 버린다.
    if (loading !== mine) {
      return;
    }
    loading = null;
    if (found === null) {
      failed = asked;
    } else {
      groups = found.content;
      total = found.totalElements;
      totalPages = found.totalPages;
      received = true;
      loaded = asked;
      failed = null;
    }
    version += 1;
    sync();
  }

  // 조건을 다시 읽어 상태를 맞추고, 받아 와야 하면 받아 온다.
  function sync(): void {
    const params = request();
    const asked = JSON.stringify(params);
    if (loaded === asked) {
      settleSelection();
    }
    publish(asked);
    if (watchers === 0 || auth.getState().status !== 'signed-in') {
      return;
    }
    if (loaded !== asked && failed !== asked && loading?.asked !== asked) {
      void load(params, asked);
    }
  }

  // 지금 쥔 결과를 낡은 것으로 친다. 다음에 맞출 때 다시 받는다(받아 오는 동안에는 앞의 결과를 보인다).
  function stale(): void {
    stopLoading();
    loaded = null;
    failed = null;
  }

  function change(next: Partial<SearchConditions>): void {
    conditions = { ...conditions, page: 0, ...next };
    sync();
  }

  auth.subscribe(() => {
    // 다음에 로그인하는 사람이 앞사람이 찾던 것을 보지 않게 비운다.
    if (auth.getState().status !== 'signed-in') {
      conditions = START;
      groups = [];
      total = 0;
      totalPages = 0;
      selected = null;
      received = false;
      pickFirst = false;
      stale();
      version += 1;
    }
    sync();
  });
  function patchMemo(callId: number, memo: string | null): void {
    const next = groups.map((group) => withMemo(group, callId, memo));
    if (next.some((group, index) => group !== groups[index])) {
      groups = next;
      version += 1;
      sync();
    }
  }

  memos.onSaved((callId, memo) => {
    patchMemo(callId, memo?.content ?? null);
  });
  state = { ...conditions, status: 'loading', groups, total, totalPages, selected };
  sync();

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    search: ({ q, callerNumber }) => {
      // 같은 것을 다시 찾은 것이면(주소를 다시 읽었을 때) 보던 쪽과 고른 번호를 그대로 둔다.
      if (q === conditions.q && callerNumber === conditions.callerNumber) {
        return;
      }
      pickFirst = q.trim() !== '' || callerNumber !== null;
      change({ q, callerNumber });
    },
    setCallerNumber: (callerNumber) => {
      change({ callerNumber });
    },
    setPeriod: (period) => {
      change({ period });
    },
    setFilters: (changes) => {
      change({ filters: { ...conditions.filters, ...changes } });
    },
    setPage: (page) => {
      change({ page: Math.max(0, Math.min(page, Math.max(0, totalPages - 1))) });
    },
    reload: () => {
      stale();
      sync();
    },
    select: (key) => {
      selected = key;
      sync();
    },
    patchMemo,
    watch: () => {
      if (watchers === 0) {
        stale();
      }
      watchers += 1;
      sync();
      return () => {
        watchers -= 1;
        if (watchers === 0) {
          stopLoading();
        }
      };
    },
  };
}

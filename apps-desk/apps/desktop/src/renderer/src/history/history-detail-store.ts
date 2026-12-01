import type { AuthStore } from '../app/auth-store';
import type { MemoStore } from '../desk/memo-store';
import type { HistoryState, HistoryStore } from './history-store';
import type { Api, CallDetail, CallSummary } from '@desk/api';

export interface HistoryDetailState {
  // 고른 통화. null 이면 상세 칸이 닫혀 있다.
  readonly callId: number | null;
  // 받아 온 상세. 받는 중이거나 받지 못했으면 null 이다.
  readonly detail: CallDetail | null;
  readonly failed: boolean;
}

export interface HistoryDetailStore {
  readonly getState: () => HistoryDetailState;
  readonly subscribe: (listener: () => void) => () => void;
  readonly select: (callId: number) => void;
  readonly close: () => void;
  // 받지 못한 상세를 다시 받는다.
  readonly reload: () => void;
  // 통화를 고친 뒤(브랜드 · 받은 사람) 서버가 준 새 상세. 보고 있는 통화면 바꾸고, 목록의 그 줄에도 옮긴다.
  readonly replace: (detail: CallDetail) => void;
  // 수신 기록 화면이 떠 있는 동안만 받아 온다. 돌려주는 함수를 부르면 그만 본다.
  readonly watch: () => () => void;
}

export interface HistoryDetailStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly list: HistoryStore;
  readonly memos: MemoStore;
}

const CLOSED: HistoryDetailState = { callId: null, detail: null, failed: false };

function conditionsOf(list: HistoryState): string {
  return JSON.stringify([list.range, list.filters, list.page]);
}

// 상세와 목록의 줄이 같이 가진 칸 가운데 고칠 수 있는 것.
function rowChanges(detail: CallDetail): Partial<CallSummary> {
  return {
    brandId: detail.brandId,
    brandName: detail.brandName,
    brandSource: detail.brandSource,
    answeredByUserId: detail.answeredByUserId,
    answeredByName: detail.answeredByName,
    answeredVia: detail.answeredVia,
  };
}

// 수신 기록에서 고른 통화와 그 상세를 쥐고 있는다. 다른 화면에 갔다 와도 고른 통화가 남도록 화면 밖에 둔다.
export function createHistoryDetailStore(options: HistoryDetailStoreOptions): HistoryDetailStore {
  const { api, auth, list, memos } = options;
  const listeners = new Set<() => void>();
  let state = CLOSED;
  let loading: AbortController | null = null;
  let releaseMemo: (() => void) | null = null;
  let watchers = 0;
  // 고른 통화가 목록에 있는지 마지막으로 본 조건.
  let checked = conditionsOf(list.getState());

  function set(next: HistoryDetailState): void {
    state = next;
    for (const listener of listeners) {
      listener();
    }
  }

  function stopLoading(): void {
    loading?.abort();
    loading = null;
  }

  function releaseKept(): void {
    releaseMemo?.();
    releaseMemo = null;
  }

  async function load(callId: number): Promise<void> {
    stopLoading();
    const mine = new AbortController();
    loading = mine;
    const detail = await api.calls.get(callId, { signal: mine.signal }).catch(() => null);
    // 그 사이 다른 통화를 골랐거나 화면에서 사라졌으면 이 답은 버린다.
    if (loading !== mine) {
      return;
    }
    loading = null;
    if (detail === null) {
      // 화면에 다시 들어와 새로 받다가 실패한 것이면 앞서 받아 둔 것을 그대로 보인다.
      if (state.detail === null) {
        set({ callId, detail: null, failed: true });
      }
      return;
    }
    // 메모를 놓았다가 다시 쥔다 — 쓰는 중이 아니면 서버의 새 메모로 바뀐다(다른 상담사가 고쳤을 수 있다).
    releaseKept();
    releaseMemo = memos.keep(callId, detail.memo);
    set({ callId, detail, failed: false });
  }

  function show(callId: number | null): void {
    stopLoading();
    releaseKept();
    set(callId === null ? CLOSED : { callId, detail: null, failed: false });
    if (callId !== null && watchers > 0) {
      void load(callId);
    }
  }

  list.subscribe(() => {
    const now = list.getState();
    const conditions = conditionsOf(now);
    if (!now.fresh || conditions === checked) {
      return;
    }
    checked = conditions;
    // 날짜 · 거름 · 쪽을 바꿔 새로 받은 목록에 고른 통화가 없으면 닫는다.
    // 통화가 끝나 저절로 다시 받은 목록으로는 닫지 않는다 — 메모를 쓰는 중에 닫히면 안 된다.
    if (state.callId !== null && !now.calls.some((call) => call.callId === state.callId)) {
      show(null);
    }
  });
  auth.subscribe(() => {
    // 다음에 로그인하는 사람이 앞사람이 보던 통화를 보지 않게 닫는다.
    if (auth.getState().status !== 'signed-in' && state.callId !== null) {
      show(null);
    }
  });
  memos.onSaved((callId, memo) => {
    list.patchCall(callId, { memo: memo?.content ?? null });
  });

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    select: (callId) => {
      if (callId !== state.callId) {
        show(callId);
      }
    },
    close: () => {
      if (state.callId !== null) {
        show(null);
      }
    },
    reload: () => {
      if (state.callId !== null) {
        set({ ...state, failed: false });
        void load(state.callId);
      }
    },
    replace: (detail) => {
      list.patchCall(detail.callId, rowChanges(detail));
      if (detail.callId === state.callId) {
        // 받아 오던 것은 고치기 전의 것이다. 늦게 와서 덮지 않게 버린다.
        stopLoading();
        set({ callId: detail.callId, detail, failed: false });
      }
    },
    watch: () => {
      // 다른 화면에서 고쳤을 수 있다. 들어올 때 다시 받는다(받는 동안에는 앞의 것을 보인다).
      if (watchers === 0 && state.callId !== null) {
        void load(state.callId);
      }
      watchers += 1;
      return () => {
        watchers -= 1;
        if (watchers === 0) {
          stopLoading();
        }
      };
    },
  };
}

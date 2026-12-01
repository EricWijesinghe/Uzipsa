import { toServerDate, untilNextServerDay } from '@desk/api';

import { NO_FILTERS, requestOf } from './history-conditions';

import type { AuthStore } from '../app/auth-store';
import type { LiveStore } from '../live/live-store';
import type { HistoryFilters, HistoryRange } from './history-conditions';
import type { Api, CallSearchParams, CallSummary } from '@desk/api';

export interface HistoryState {
  readonly range: HistoryRange;
  readonly filters: HistoryFilters;
  // 0 부터 센다.
  readonly page: number;
  // loading: 아직 한 번도 못 받았다. failed: 지금 조건으로 받아 오지 못했다.
  readonly status: 'loading' | 'ready' | 'failed';
  readonly calls: readonly CallSummary[];
  // 쥐고 있는 목록이 지금 조건으로 받은 것인가. 조건을 바꿔 다시 받는 동안에는 false 다.
  readonly fresh: boolean;
  // 조건에 맞는 통화 전체 수와 쪽 수.
  readonly total: number;
  readonly totalPages: number;
  // 서버 달력의 오늘. 이 뒤 날짜는 고를 수 없다.
  readonly today: string;
}

export interface HistoryStore {
  readonly getState: () => HistoryState;
  readonly subscribe: (listener: () => void) => () => void;
  readonly setRange: (range: HistoryRange) => void;
  readonly setFilters: (changes: Partial<HistoryFilters>) => void;
  readonly resetFilters: () => void;
  readonly setPage: (page: number) => void;
  // 지금 조건으로 다시 받는다("다시 불러오기").
  readonly reload: () => void;
  // 통화를 고친 뒤 그 줄에 옮겨 적는다. 목록을 다시 받지는 않는다 — 고친 줄이 그 자리에서 사라지지 않게.
  readonly patchCall: (callId: number, changes: Partial<CallSummary>) => void;
  // 수신 기록 화면이 떠 있는 동안만 받아 온다. 돌려주는 함수를 부르면 그만 본다.
  readonly watch: () => () => void;
}

export interface HistoryStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
}

// 글자를 치는 동안에는 받아 오지 않는다. 이만큼 쉬면 받아 온다.
export const HISTORY_TYPING_DELAY_MS = 200;
// 통화가 끝났다는 메시지가 잇달아 올 수 있다. 조금 모았다가 한 번만 받는다.
const RELOAD_DELAY_MS = 300;

// 수신 기록의 조건(기간 · 거름 · 쪽)과 받아 온 통화를 쥐고 있는다. 다른 화면에 갔다 와도 보던 조건이 남도록 화면 밖에 둔다.
// 거르는 일은 서버가 한다. 서버는 목록이 바뀌었다고 알려 주지 않으므로, 화면에 들어올 때마다 다시 받고,
// 오늘이 기간에 들어 있으면 통화가 실시간 목록에서 빠질 때(끝났을 때)와 다시 연결됐을 때도 다시 받는다.
export function createHistoryStore(options: HistoryStoreOptions): HistoryStore {
  const { api, auth, live } = options;
  const listeners = new Set<() => void>();
  // null 이면 오늘 하루를 본다 — 날이 바뀌면 새 날로 따라간다.
  let range: HistoryRange | null = null;
  let filters = NO_FILTERS;
  let page = 0;
  let calls: readonly CallSummary[] = [];
  let total = 0;
  let totalPages = 0;
  // 한 번이라도 받았는가. 받은 뒤에는 조건을 바꿔 다시 받아 오는 동안에도 앞의 목록을 보인다.
  let received = false;
  // 지금 쥐고 있는 목록을 받은 조건과, 받지 못한 조건.
  let loaded: string | null = null;
  let failed: string | null = null;
  // 쥐고 있는 목록의 조건. 낡았다고 쳐서 다시 받는 동안에도 그대로다.
  let shown: string | null = null;
  let loading: { readonly asked: string; readonly abort: AbortController } | null = null;
  // 쉬었다가 받으려고 기다리는 중인 조건.
  let waiting: { readonly asked: string; readonly timer: ReturnType<typeof setTimeout> } | null =
    null;
  let watchers = 0;
  let dayTimer: ReturnType<typeof setTimeout> | undefined;
  let liveIds = new Set<number>();
  let synced = false;
  let state: HistoryState;
  let signature = '';
  let version = 0;

  function today(): string {
    return toServerDate(live.now());
  }

  function currentRange(): HistoryRange {
    return range ?? { from: today(), to: today() };
  }

  function statusOf(asked: string): HistoryState['status'] {
    if (failed === asked) {
      return 'failed';
    }
    return received ? 'ready' : 'loading';
  }

  function stopWaiting(): void {
    clearTimeout(waiting?.timer);
    waiting = null;
  }

  function stopLoading(): void {
    loading?.abort.abort();
    loading = null;
  }

  async function load(request: CallSearchParams, asked: string): Promise<void> {
    stopLoading();
    const mine = { asked, abort: new AbortController() };
    loading = mine;
    const found = await api.calls.list(request, { signal: mine.abort.signal }).catch(() => null);
    // 그 사이 다른 조건으로 다시 받기 시작했거나 화면에서 사라졌으면 이 답은 버린다.
    if (loading !== mine) {
      return;
    }
    loading = null;
    if (found === null) {
      failed = asked;
    } else {
      calls = found.content;
      total = found.totalElements;
      totalPages = found.totalPages;
      received = true;
      loaded = asked;
      shown = asked;
      failed = null;
    }
    version += 1;
    sync();
  }

  function publish(now: HistoryRange, asked: string): void {
    const next: HistoryState = {
      range: now,
      filters,
      page,
      status: statusOf(asked),
      calls,
      fresh: shown === asked,
      total,
      totalPages,
      today: today(),
    };
    const nextSignature = JSON.stringify([
      now,
      filters,
      page,
      next.status,
      next.fresh,
      next.today,
      version,
    ]);
    if (nextSignature !== signature) {
      signature = nextSignature;
      state = next;
      for (const listener of listeners) {
        listener();
      }
    }
  }

  // 조건을 다시 읽어 상태를 맞추고, 받아 와야 하면 받아 온다. delay 는 받아 오기 전에 쉬는 시간이다.
  function sync(delay = 0): void {
    const day = today();
    // 오늘 하루를 골라 둔 것은 오늘을 따라가는 것으로 친다. 그래야 날이 바뀌어도 어제에 머물지 않는다.
    if (range?.from === day && range.to === day) {
      range = null;
    }
    const now = currentRange();
    const request = requestOf(now, filters, page);
    const asked = JSON.stringify(request);
    publish(now, asked);

    clearTimeout(dayTimer);
    if (watchers === 0 || auth.getState().status !== 'signed-in') {
      stopWaiting();
      return;
    }
    // 날이 바뀌면 "오늘"이 달라진다. 오늘을 보고 있었으면 새 날의 목록을 받는다.
    dayTimer = setTimeout(sync, untilNextServerDay(live.now()));
    if (loaded === asked || failed === asked || loading?.asked === asked) {
      stopWaiting();
      return;
    }
    // 같은 조건으로 이미 기다리는 중이면 그대로 둔다 — 다른 일로 다시 맞출 때 쉬는 시간이 줄지 않게.
    if (waiting?.asked !== asked) {
      stopWaiting();
      const timer = setTimeout(() => {
        waiting = null;
        void load(request, asked);
      }, delay);
      waiting = { asked, timer };
    }
  }

  // 지금 쥔 목록을 낡은 것으로 친다. 다음에 맞출 때 다시 받는다(받아 오는 동안에는 앞의 목록을 보인다).
  function stale(): void {
    stopLoading();
    loaded = null;
    failed = null;
  }

  function change(delay: number, apply: () => void): void {
    apply();
    sync(delay);
  }

  function followLive(): void {
    const next = live.getState();
    const ids = new Set(next.calls.map((call) => call.callId));
    const left = [...liveIds].some((id) => !ids.has(id));
    const resynced = next.synced && !synced;
    liveIds = ids;
    synced = next.synced;
    const now = currentRange();
    const day = today();
    // 지난 날만 보고 있으면 통화가 끝나도 바뀔 것이 없다.
    const changed = (left || resynced) && received && now.from <= day && day <= now.to;
    // 연결이 끊겨 못 받았던 것은 다시 붙으면 받아 본다.
    const retry = resynced && failed !== null;
    if (changed || retry) {
      stale();
      sync(RELOAD_DELAY_MS);
    } else {
      // 서버 시각을 처음 알게 되면 "오늘"이 PC 가 알던 날과 다를 수 있다.
      sync();
    }
  }

  live.subscribe(followLive);
  auth.subscribe(() => {
    // 다음에 로그인하는 사람이 앞사람이 보던 조건과 목록을 보지 않게 비운다.
    if (auth.getState().status !== 'signed-in') {
      range = null;
      filters = NO_FILTERS;
      page = 0;
      calls = [];
      total = 0;
      totalPages = 0;
      received = false;
      shown = null;
      stale();
      version += 1;
    }
    sync();
  });
  state = {
    range: currentRange(),
    filters,
    page,
    status: 'loading',
    calls,
    fresh: false,
    total,
    totalPages,
    today: today(),
  };
  sync();

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    setRange: (next) => {
      const now = currentRange();
      // 같은 날짜를 다시 고른 것이면(주소에 적힌 날짜를 다시 읽었을 때) 보던 쪽을 그대로 둔다.
      if (next.from === now.from && next.to === now.to) {
        return;
      }
      change(0, () => {
        range = next;
        page = 0;
      });
    },
    setFilters: (changes) => {
      // 글자를 치는 동안에는 쉬었다가 받는다. 그 밖의 거름은 바로 받는다.
      const typing = changes.query !== undefined && changes.query !== filters.query;
      change(typing ? HISTORY_TYPING_DELAY_MS : 0, () => {
        filters = { ...filters, ...changes };
        page = 0;
      });
    },
    resetFilters: () => {
      change(0, () => {
        filters = NO_FILTERS;
        page = 0;
      });
    },
    setPage: (next) => {
      change(0, () => {
        page = Math.max(0, Math.min(next, Math.max(0, totalPages - 1)));
      });
    },
    reload: () => {
      change(0, stale);
    },
    patchCall: (callId, changes) => {
      if (calls.some((call) => call.callId === callId)) {
        calls = calls.map((call) => (call.callId === callId ? { ...call, ...changes } : call));
        version += 1;
        sync();
      }
    },
    watch: () => {
      // 다른 화면에서 메모 · 브랜드를 고쳤을 수 있다. 들어올 때마다 다시 받는다.
      if (watchers === 0) {
        stale();
      }
      watchers += 1;
      sync();
      return () => {
        watchers -= 1;
        if (watchers === 0) {
          stopWaiting();
          stopLoading();
          clearTimeout(dayTimer);
        }
      };
    },
  };
}

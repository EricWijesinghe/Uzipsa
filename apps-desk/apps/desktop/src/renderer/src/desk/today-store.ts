import { toServerDate, untilNextServerDay } from '@desk/api';

import type { AuthStore } from '../app/auth-store';
import type { LiveStore } from '../live/live-store';
import type { Api, CallSummary } from '@desk/api';

export interface TodayState {
  // 오늘 목록을 한 번이라도 받았는가.
  readonly loaded: boolean;
  // 오늘 들어온 전화(끝난 것과 울리는 것 모두). 최신순.
  readonly calls: readonly CallSummary[];
}

export interface TodayStore {
  readonly getState: () => TodayState;
  readonly subscribe: (listener: () => void) => () => void;
  // 통화를 고친 뒤(브랜드 · 받은 사람) 목록의 그 줄도 바뀌도록 다시 받는다.
  readonly reload: () => void;
}

export interface TodayStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
}

// 서버가 한 번에 주는 최대 건수. 오늘 것이 이보다 많으면 끝까지 이어서 받는다.
const PAGE_SIZE = 100;
// 통화가 끝나면 목록에서 빼라는 메시지가 여러 개 잇달아 올 수 있다. 조금 모았다가 한 번만 받는다.
const RELOAD_DELAY_MS = 300;
const RETRY_MS = 5_000;

const EMPTY: TodayState = { loaded: false, calls: [] };

// 로그인해 있는 동안 "오늘 들어온 전화"를 쥐고 있는다. 서버는 목록이 바뀌었다고 따로 알려 주지 않으므로,
// 통화가 실시간 목록에서 빠질 때(끝났거나 한참 신호가 없을 때) · 다시 연결됐을 때 · 날이 바뀔 때 다시 받는다.
export function createTodayStore(options: TodayStoreOptions): TodayStore {
  const { api, auth, live } = options;
  const listeners = new Set<() => void>();
  let state = EMPTY;
  let running = false;
  let loading: AbortController | null = null;
  let reloadTimer: ReturnType<typeof setTimeout> | undefined;
  let dayTimer: ReturnType<typeof setTimeout> | undefined;
  let liveIds = new Set<number>();
  // 지금 쥐고 있는 목록이 서버 달력으로 며칠 것인지.
  let loadedDate: string | null = null;
  let synced = false;
  // 로그인한 뒤 처음 맞춘 것은 세지 않는다 — 그때는 로그인하면서 이미 받고 있다.
  let syncedBefore = false;

  function set(next: TodayState): void {
    state = next;
    for (const listener of listeners) {
      listener();
    }
  }

  function cancel(): void {
    loading?.abort();
    loading = null;
    clearTimeout(reloadTimer);
    clearTimeout(dayTimer);
  }

  async function fetchAll(date: string, signal: AbortSignal): Promise<CallSummary[]> {
    const page = async (index: number): ReturnType<Api['calls']['list']> =>
      api.calls.list({ from: date, to: date, page: index, size: PAGE_SIZE }, { signal });
    const first = await page(0);
    const rest = await Promise.all(
      Array.from({ length: Math.max(0, first.totalPages - 1) }, async (_unused, index) =>
        page(index + 1),
      ),
    );
    return [first, ...rest].flatMap((each) => each.content);
  }

  function reloadSoon(delay = RELOAD_DELAY_MS): void {
    clearTimeout(reloadTimer);
    reloadTimer = setTimeout(() => {
      void load();
    }, delay);
  }

  async function load(): Promise<void> {
    loading?.abort();
    const attempt = new AbortController();
    loading = attempt;
    const date = toServerDate(live.now());
    try {
      const calls = await fetchAll(date, attempt.signal);
      if (!attempt.signal.aborted) {
        loadedDate = date;
        set({ loaded: true, calls });
        clearTimeout(dayTimer);
        dayTimer = setTimeout(reloadSoon, untilNextServerDay(live.now()));
      }
    } catch {
      // 못 받았으면 앞의 목록을 그대로 두고 조금 뒤에 다시 받는다.
      if (!attempt.signal.aborted) {
        reloadSoon(RETRY_MS);
      }
    }
  }

  function followLive(): void {
    const next = live.getState();
    const ids = new Set(next.calls.map((call) => call.callId));
    const left = [...liveIds].some((id) => !ids.has(id));
    const resynced = next.synced && !synced && syncedBefore;
    // 서버 시각은 연결이 붙어야 안다. 그 전에 PC 시계로 받은 목록이 다른 날 것이었으면 다시 받는다.
    const otherDay = next.synced && loadedDate !== null && loadedDate !== toServerDate(live.now());
    liveIds = ids;
    syncedBefore ||= next.synced;
    synced = next.synced;
    if (running && (left || resynced || otherDay)) {
      reloadSoon();
    }
  }

  function followAuth(): void {
    const signedIn = auth.getState().status === 'signed-in';
    if (signedIn && !running) {
      running = true;
      reloadSoon(0);
    } else if (!signedIn && running) {
      running = false;
      syncedBefore = false;
      loadedDate = null;
      cancel();
      // 다음에 로그인하는 사람이 앞사람이 보던 목록을 보지 않게 비운다.
      set(EMPTY);
    }
  }

  live.subscribe(followLive);
  auth.subscribe(followAuth);
  followAuth();

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    reload: () => {
      if (running) {
        reloadSoon();
      }
    },
  };
}

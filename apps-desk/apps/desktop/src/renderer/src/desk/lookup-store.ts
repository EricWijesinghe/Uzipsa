import type { AuthStore } from '../app/auth-store';
import type { Api, Brand, InflowSource, QuickTag, Region, UserSummary } from '@desk/api';

export interface LookupState {
  // 브랜드 정하기 · 견적에서 고를 브랜드(켜진 것). 아직 못 받았으면 비어 있다.
  readonly brands: readonly Brand[];
  // 받은 사람으로 고를 수 있는 사람들. 그만둔 사람도 들어 있다.
  readonly users: readonly UserSummary[];
  // 견적에서 고를 지역 · 유입 경로(켜진 것).
  readonly regions: readonly Region[];
  readonly inflowSources: readonly InflowSource[];
  // 메모 아래의 빠른 태그. 관리자가 정한 순서 그대로다. 관리자가 다 지웠으면 비어 있다.
  readonly quickTags: readonly QuickTag[];
}

export interface LookupStore {
  readonly getState: () => LookupState;
  readonly subscribe: (listener: () => void) => () => void;
  // 고르는 메뉴를 펼칠 때 부른다. 그 사이 관리자가 바꾼 것이 보이도록 다시 받는다.
  readonly refresh: () => void;
}

export interface LookupStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
}

const RETRY_MS = 5_000;
const EMPTY: LookupState = {
  brands: [],
  users: [],
  regions: [],
  inflowSources: [],
  quickTags: [],
};

// 로그인해 있는 동안 고르는 메뉴 · 견적 칸 · 메모에 쓸 목록(브랜드 · 상담사 · 지역 · 유입 경로 · 빠른 태그)을 쥐고 있는다.
// 메뉴를 펼친 뒤에 받으면 빈 메뉴가 먼저 뜨므로 로그인하자마자 받아 둔다.
export function createLookupStore(options: LookupStoreOptions): LookupStore {
  const { api, auth } = options;
  const listeners = new Set<() => void>();
  let state = EMPTY;
  let running = false;
  let loading: AbortController | null = null;
  let retryTimer: ReturnType<typeof setTimeout> | undefined;

  function set(next: LookupState): void {
    state = next;
    for (const listener of listeners) {
      listener();
    }
  }

  async function load(): Promise<void> {
    clearTimeout(retryTimer);
    loading?.abort();
    const attempt = new AbortController();
    loading = attempt;
    const { signal } = attempt;
    const [brands, users, regions, inflowSources, quickTags] = await Promise.all([
      api.catalog.brands({ signal }).catch(() => null),
      api.catalog.users({ signal }).catch(() => null),
      api.catalog.regions({ signal }).catch(() => null),
      api.catalog.inflowSources({ signal }).catch(() => null),
      api.catalog.quickTags({ signal }).catch(() => null),
    ]);
    if (signal.aborted) {
      return;
    }
    // 못 받은 쪽은 앞의 목록을 그대로 두고 조금 뒤에 다시 받는다.
    set({
      brands: brands ?? state.brands,
      users: users ?? state.users,
      regions: regions ?? state.regions,
      inflowSources: inflowSources ?? state.inflowSources,
      quickTags: quickTags ?? state.quickTags,
    });
    if ([brands, users, regions, inflowSources, quickTags].includes(null)) {
      retryTimer = setTimeout(() => {
        void load();
      }, RETRY_MS);
    }
  }

  function followAuth(): void {
    const signedIn = auth.getState().status === 'signed-in';
    if (signedIn && !running) {
      running = true;
      void load();
    } else if (!signedIn && running) {
      running = false;
      clearTimeout(retryTimer);
      loading?.abort();
      loading = null;
      set(EMPTY);
    }
  }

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
    refresh: () => {
      if (running) {
        void load();
      }
    },
  };
}

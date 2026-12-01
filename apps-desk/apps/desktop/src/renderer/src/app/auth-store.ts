import { isRejection, retryDelay } from '@desk/api';

import type { Api, LoginRequest, MyProfile } from '@desk/api';

export type AuthState =
  // 켜는 중. 보관해 둔 갱신 토큰으로 로그인해 보고 있다.
  | { readonly status: 'starting' }
  // expired 가 참이면 쓰던 세션이 끊겨서 돌아온 것이다(만료 · 계정 중지 · 다른 곳에서 끊김).
  | { readonly status: 'signed-out'; readonly expired: boolean }
  | { readonly status: 'signed-in'; readonly profile: MyProfile }
  // 갱신 토큰은 있는데 서버에 닿지 못했다. 로그인이 풀린 것은 아니다. 뒤에서 계속 다시 해 본다.
  | { readonly status: 'unreachable' };

export interface AuthStore {
  readonly getState: () => AuthState;
  readonly subscribe: (listener: () => void) => () => void;
  // 앱을 켤 때 한 번 부른다.
  readonly start: () => Promise<void>;
  // 실패하면 던진다. 문구는 화면이 오류에서 만든다.
  readonly login: (request: LoginRequest) => Promise<void>;
  readonly logout: () => Promise<void>;
  // 서버에 닿지 못했을 때 기다리지 않고 지금 다시 해 본다("다시 연결" 단추).
  readonly retry: () => Promise<void>;
  // 로그인 화면으로 간다. 비밀번호를 바꾼 뒤처럼 세션이 이미 끝나 있을 때 쓴다.
  readonly leave: () => void;
  // 내 정보(이름 · 배정된 키폰)를 다시 받는다. 로그인해 있을 때만 하고, 달라졌으면 알린다.
  readonly refreshProfile: () => Promise<void>;
  // 뒤에서 다시 해 보는 것을 그만둔다.
  readonly dispose: () => void;
}

export interface AuthStoreOptions {
  readonly api: Api;
  readonly loadRefreshToken: () => Promise<string | null>;
  // 로그인 창과 상담 창을 오간다.
  readonly setWindowMode: (mode: 'login' | 'main') => void;
  // 서버에 닿지 못했다. 까닭을 연결 기록에 남기는 데 쓴다.
  readonly onUnreachable?: ((error: unknown) => void) | undefined;
}

// 켜져 있는 동안 관리자가 내 키폰 배정이나 이름을 바꿀 수 있다. 서버가 따로 알려 주지 않아 이 간격으로 다시 받는다.
export const PROFILE_REFRESH_MS = 60_000;

function sameProfile(one: MyProfile, other: MyProfile): boolean {
  return JSON.stringify(one) === JSON.stringify(other);
}

export function createAuthStore(options: AuthStoreOptions): AuthStore {
  const { api, setWindowMode } = options;
  const listeners = new Set<() => void>();
  let state: AuthState = { status: 'starting' };
  // 서버에 닿지 못한 동안 뒤에서 다시 해 보는 것. 실시간 연결과 같은 간격으로 늘려 가고, 끝까지 가면 마지막 값으로 계속한다 —
  // 멈추면 누가 단추를 누를 때까지 전화 알림을 못 받는다(PC 를 켤 때 망보다 프로그램이 먼저 뜨는 경우).
  let retryTimer: ReturnType<typeof setTimeout> | undefined;
  let failures = 0;
  let resuming: Promise<void> | null = null;
  // 사람이 로그인 · 로그아웃하면 올린다. 그 전에 시작한 복원이 늦게 끝나 그 결과를 덮지 않게 한다.
  let turn = 0;
  let profileTimer: ReturnType<typeof setInterval> | undefined;

  async function refreshProfile(): Promise<void> {
    const before = state;
    if (before.status !== 'signed-in') {
      return;
    }
    // 못 받으면 다음 차례에 다시 받는다. 세션이 끝난 것이면 세션이 따로 알린다.
    const profile = await api.me.get().catch(() => null);
    // 받아 오는 사이 로그아웃했거나 다른 사람이 로그인했으면 버린다.
    if (profile !== null && state === before && !sameProfile(before.profile, profile)) {
      set({ status: 'signed-in', profile });
    }
  }

  function set(next: AuthState): void {
    state = next;
    if (next.status !== 'signed-in') {
      clearInterval(profileTimer);
      profileTimer = undefined;
    } else {
      profileTimer ??= setInterval(() => {
        void refreshProfile();
      }, PROFILE_REFRESH_MS);
    }
    setWindowMode(next.status === 'signed-out' ? 'login' : 'main');
    for (const listener of listeners) {
      listener();
    }
  }

  function settle(next: AuthState): void {
    clearTimeout(retryTimer);
    failures = 0;
    set(next);
  }

  // 사람이 직접 상태를 정했다. 뒤에서 하던 복원은 버린다.
  function takeOver(next: AuthState): void {
    turn += 1;
    settle(next);
  }

  // 보관해 둔 갱신 토큰으로 로그인하고 내 정보를 받는다.
  async function restore(mine: number): Promise<void> {
    const current = (): boolean => mine === turn;
    try {
      if (!(await api.session.restore())) {
        if (current()) {
          settle({ status: 'signed-out', expired: true });
        }
        return;
      }
      const profile = await api.me.get();
      if (current()) {
        settle({ status: 'signed-in', profile });
      }
    } catch (error) {
      if (!current()) {
        return;
      }
      // 갱신이 거절돼 세션이 끝났으면 로그인부터 다시 한다.
      if (!api.session.isSignedIn()) {
        settle({ status: 'signed-out', expired: true });
        return;
      }
      // 토큰은 받았는데 서버가 내 정보를 내주지 않는다(없어진 계정 등). 다시 해도 같으니 세션을 끝내고 로그인부터 다시 하게 한다.
      if (isRejection(error)) {
        await api.auth.logout().catch(() => undefined);
        if (current()) {
          settle({ status: 'signed-out', expired: true });
        }
        return;
      }
      // 연결 문제(연결 실패 · 시간 초과 · 서버 장애)면 세션을 남겨 두고 뒤에서 다시 해 본다.
      options.onUnreachable?.(error);
      if (state.status !== 'unreachable') {
        set({ status: 'unreachable' });
      }
      failures += 1;
      clearTimeout(retryTimer);
      retryTimer = setTimeout(() => {
        void resume(true);
      }, retryDelay(failures));
    }
  }

  // quiet 면 화면을 건드리지 않고 해 본다 — "서버 연결 끊김"이 보이는 채로 뒤에서 되풀이하는 시도다.
  async function resume(quiet: boolean): Promise<void> {
    clearTimeout(retryTimer);
    if (!quiet) {
      set({ status: 'starting' });
    }
    // 이미 해 보는 중이면 그 결과를 같이 기다린다. 같은 요청을 겹쳐 보내지 않는다.
    resuming ??= restore(turn).finally(() => {
      resuming = null;
    });
    return resuming;
  }

  api.session.onSignedOut((reason) => {
    // 로그아웃은 logout() 이, 비밀번호 변경은 그 대화상자가(성공 안내를 보인 뒤) 로그인 화면으로 보낸다.
    if (reason === 'expired' && state.status === 'signed-in') {
      set({ status: 'signed-out', expired: true });
    }
  });

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    start: async () => {
      // 갱신 토큰이 없으면 서버에 물을 것도 없다. 바로 로그인 창을 띄운다.
      if ((await options.loadRefreshToken()) === null) {
        set({ status: 'signed-out', expired: false });
        return;
      }
      await resume(false);
    },
    login: async (request) => {
      const profile = await api.auth.login(request);
      takeOver({ status: 'signed-in', profile });
    },
    logout: async () => {
      await api.auth.logout();
      takeOver({ status: 'signed-out', expired: false });
    },
    retry: async () => resume(false),
    leave: () => {
      takeOver({ status: 'signed-out', expired: false });
    },
    refreshProfile,
    dispose: () => {
      turn += 1;
      clearTimeout(retryTimer);
      clearInterval(profileTimer);
    },
  };
}

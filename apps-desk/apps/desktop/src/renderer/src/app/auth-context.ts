import { createContext, use, useSyncExternalStore } from 'react';

import type { AuthState, AuthStore } from './auth-store';
import type { MyProfile } from '@desk/api';

export const AuthContext = createContext<AuthStore | null>(null);

export function useAuthStore(): AuthStore {
  const store = use(AuthContext);
  if (store === null) {
    throw new Error('useAuthStore 는 AuthContext 안에서만 쓸 수 있다');
  }
  return store;
}

export function useAuthState(): AuthState {
  const store = useAuthStore();
  return useSyncExternalStore(store.subscribe, store.getState);
}

// 로그인한 사람. 켜는 중이거나 서버에 닿지 못했으면 null 이다.
export function useProfile(): MyProfile | null {
  const state = useAuthState();
  return state.status === 'signed-in' ? state.profile : null;
}

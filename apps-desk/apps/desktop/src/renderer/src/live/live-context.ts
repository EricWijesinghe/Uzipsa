import { createContext, use, useSyncExternalStore } from 'react';

import type { LiveState, LiveStore } from './live-store';

export const LiveContext = createContext<LiveStore | null>(null);

export function useLiveStore(): LiveStore {
  const store = use(LiveContext);
  if (store === null) {
    throw new Error('useLiveStore 는 LiveContext 안에서만 쓸 수 있다');
  }
  return store;
}

export function useLiveState(): LiveState {
  const store = useLiveStore();
  return useSyncExternalStore(store.subscribe, store.getState);
}

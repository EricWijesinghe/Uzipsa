import { createContext, use, useSyncExternalStore } from 'react';

import type { HistoryDetailState, HistoryDetailStore } from './history-detail-store';
import type { HistoryState, HistoryStore } from './history-store';

export interface HistoryStores {
  // 조건과 통화 목록.
  readonly list: HistoryStore;
  // 고른 통화와 그 상세.
  readonly detail: HistoryDetailStore;
}

export const HistoryContext = createContext<HistoryStores | null>(null);

function useHistoryStores(): HistoryStores {
  const stores = use(HistoryContext);
  if (stores === null) {
    throw new Error('수신 기록 저장소는 HistoryContext 안에서만 쓸 수 있다');
  }
  return stores;
}

export function useHistoryStore(): HistoryStore {
  return useHistoryStores().list;
}

export function useHistoryState(): HistoryState {
  const store = useHistoryStore();
  return useSyncExternalStore(store.subscribe, store.getState);
}

export function useHistoryDetailStore(): HistoryDetailStore {
  return useHistoryStores().detail;
}

export function useHistoryDetailState(): HistoryDetailState {
  const store = useHistoryDetailStore();
  return useSyncExternalStore(store.subscribe, store.getState);
}

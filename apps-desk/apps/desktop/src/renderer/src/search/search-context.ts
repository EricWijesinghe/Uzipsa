import { createContext, use, useSyncExternalStore } from 'react';

import type { SearchState, SearchStore } from './search-store';

export const SearchContext = createContext<SearchStore | null>(null);

export function useSearchStore(): SearchStore {
  const store = use(SearchContext);
  if (store === null) {
    throw new Error('useSearchStore 는 SearchContext 안에서만 쓸 수 있다');
  }
  return store;
}

export function useSearchState(): SearchState {
  const store = useSearchStore();
  return useSyncExternalStore(store.subscribe, store.getState);
}

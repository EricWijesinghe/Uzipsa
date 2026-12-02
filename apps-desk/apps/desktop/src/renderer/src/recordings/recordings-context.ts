import { createContext, use, useSyncExternalStore } from 'react';

import type { RecordingsState, RecordingsStore } from './recordings-store';

export const RecordingsContext = createContext<RecordingsStore | null>(null);

export function useRecordingsState(): RecordingsState {
  const store = use(RecordingsContext);
  if (store === null) {
    throw new Error('useRecordingsState 는 RecordingsContext 안에서만 쓸 수 있다');
  }
  return useSyncExternalStore(store.subscribe, store.getState);
}

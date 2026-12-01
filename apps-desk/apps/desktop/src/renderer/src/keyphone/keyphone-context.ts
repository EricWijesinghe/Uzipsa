import { createContext, use, useSyncExternalStore } from 'react';

import type { KeyphoneState } from './keyphone-state';
import type { KeyphoneStore } from './keyphone-store-types';

export const KeyphoneContext = createContext<KeyphoneStore | null>(null);

export function useKeyphoneStore(): KeyphoneStore {
  const store = use(KeyphoneContext);
  if (store === null) {
    throw new Error('useKeyphoneStore 는 KeyphoneContext 안에서만 쓸 수 있다');
  }
  return store;
}

export function useKeyphoneState(): KeyphoneState {
  const store = useKeyphoneStore();
  return useSyncExternalStore(store.subscribe, store.getState);
}

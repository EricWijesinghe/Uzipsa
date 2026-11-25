import { createContext, useContext, useSyncExternalStore, type ReactNode } from 'react';

import type { Api } from './client';
import type { SessionState } from './session';

const ApiContext = createContext<Api | null>(null);

export function ApiProvider({ api, children }: { api: Api; children: ReactNode }) {
  return <ApiContext.Provider value={api}>{children}</ApiContext.Provider>;
}

export function useApi(): Api {
  const api = useContext(ApiContext);
  if (!api) throw new Error('useApi outside ApiProvider');
  return api;
}

/** Signed-in state; re-renders on sign-in, sign-out and a subject change. */
export function useSession(): SessionState {
  const { session } = useApi();
  return useSyncExternalStore(session.subscribe, session.snapshot, session.snapshot);
}

import { createContext, use, useSyncExternalStore } from 'react';

import type { CallTabsState, CallTabsStore } from './call-tabs-store';
import type { LookupState, LookupStore } from './lookup-store';
import type { MemoState, MemoStore } from './memo-store';
import type { QuoteState, QuoteStore } from './quote-store';
import type { TodayState, TodayStore } from './today-store';

export interface DeskStores {
  readonly today: TodayStore;
  readonly tabs: CallTabsStore;
  readonly memos: MemoStore;
  readonly lookups: LookupStore;
  readonly quotes: QuoteStore;
}

export const DeskContext = createContext<DeskStores | null>(null);

export function useDeskStores(): DeskStores {
  const stores = use(DeskContext);
  if (stores === null) {
    throw new Error('useDeskStores 는 DeskContext 안에서만 쓸 수 있다');
  }
  return stores;
}

export function useTodayState(): TodayState {
  const { today } = useDeskStores();
  return useSyncExternalStore(today.subscribe, today.getState);
}

export function useCallTabsState(): CallTabsState {
  const { tabs } = useDeskStores();
  return useSyncExternalStore(tabs.subscribe, tabs.getState);
}

export function useMemoState(callId: number): MemoState {
  const { memos } = useDeskStores();
  return useSyncExternalStore(memos.subscribe, () => memos.get(callId));
}

export function useLookupState(): LookupState {
  const { lookups } = useDeskStores();
  return useSyncExternalStore(lookups.subscribe, lookups.getState);
}

export function useQuoteState(): QuoteState {
  const { quotes } = useDeskStores();
  return useSyncExternalStore(quotes.subscribe, quotes.getState);
}

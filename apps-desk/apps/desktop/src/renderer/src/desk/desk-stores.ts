import { createCallTabsStore } from './call-tabs-store';
import { createLookupStore } from './lookup-store';
import { createMemoStore } from './memo-store';
import { createQuoteStore } from './quote-store';
import { createTodayStore } from './today-store';

import type { AuthStore } from '../app/auth-store';
import type { LiveStore } from '../live/live-store';
import type { DeskStores } from './desk-context';
import type { Api } from '@desk/api';

export interface DeskStoresOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
}

// 상담 화면이 쓰는 저장소들. 다른 화면에 갔다 와도 남도록 화면 밖에서 한 번 만든다.
export function createDeskStores(options: DeskStoresOptions): DeskStores {
  const tabs = createCallTabsStore(options);
  const lookups = createLookupStore(options);
  return {
    today: createTodayStore(options),
    tabs,
    memos: createMemoStore({ ...options, tabs }),
    lookups,
    quotes: createQuoteStore({ api: options.api, auth: options.auth, tabs, lookups }),
  };
}

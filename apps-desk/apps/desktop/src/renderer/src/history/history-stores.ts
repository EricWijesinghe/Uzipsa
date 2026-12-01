import { createHistoryDetailStore } from './history-detail-store';
import { createHistoryStore } from './history-store';

import type { AuthStore } from '../app/auth-store';
import type { MemoStore } from '../desk/memo-store';
import type { LiveStore } from '../live/live-store';
import type { HistoryStores } from './history-context';
import type { Api } from '@desk/api';

export interface HistoryStoresOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
  // 메모는 상담 화면과 같은 저장소로 쓴다. 같은 통화를 양쪽에서 열어도 같은 글을 본다.
  readonly memos: MemoStore;
}

// 수신 기록 화면이 쓰는 저장소들. 다른 화면에 갔다 와도 남도록 화면 밖에서 한 번 만든다.
export function createHistoryStores(options: HistoryStoresOptions): HistoryStores {
  const { api, auth, live, memos } = options;
  const list = createHistoryStore({ api, auth, live });
  return { list, detail: createHistoryDetailStore({ api, auth, list, memos }) };
}

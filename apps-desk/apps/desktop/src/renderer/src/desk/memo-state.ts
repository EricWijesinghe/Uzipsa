import { isApiError } from '@desk/api';

import type { CallMemo } from '@desk/api';

// idle: 손댄 적 없고 서버에도 메모가 없다. saving: 저장을 기다리거나 하는 중.
// failed: 저장하지 못했다 — 쓴 글은 그대로 쥐고 스스로 다시 저장해 본다.
export type MemoStatus = 'idle' | 'saving' | 'saved' | 'failed';

export interface MemoState {
  readonly text: string;
  readonly status: MemoStatus;
  // 마지막으로 저장된 때와 저장한 사람. 저장된 적이 없거나 지웠으면 사람은 null 이다.
  readonly savedAt: Date | null;
  readonly savedBy: { readonly userId: string; readonly name: string } | null;
}

export const EMPTY: MemoState = { text: '', status: 'idle', savedAt: null, savedBy: null };

export function fromServer(memo: CallMemo | null): MemoState {
  return memo === null
    ? EMPTY
    : {
        text: memo.content,
        status: 'saved',
        savedAt: memo.updatedAt,
        savedBy: { userId: memo.updatedByUserId, name: memo.updatedByName },
      };
}

// 쥐고 있는 메모가 서버가 준 것과 같은가. 같으면 바꿔 적을 것이 없다.
export function sameMemo(state: MemoState, memo: CallMemo | null): boolean {
  return memo === null
    ? state.text === ''
    : state.text === memo.content && state.savedAt?.getTime() === memo.updatedAt.getTime();
}

// 다시 해 보면 될 수도 있는 실패인가. 서버가 내용을 거절한 것(4xx)은 다시 보내도 같다.
export function worthRetrying(error: unknown): boolean {
  if (!isApiError(error)) {
    return false;
  }
  if (error.kind === 'server') {
    return (error.status ?? 0) >= 500;
  }
  return error.kind === 'network' || error.kind === 'timeout' || error.kind === 'http';
}

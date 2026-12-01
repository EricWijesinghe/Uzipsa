import { EMPTY, fromServer, sameMemo, worthRetrying } from './memo-state';

import type { AuthStore } from '../app/auth-store';
import type { LiveStore } from '../live/live-store';
import type { CallTabsStore } from './call-tabs-store';
import type { MemoState } from './memo-state';
import type { Api, CallMemo } from '@desk/api';

export type { MemoState, MemoStatus } from './memo-state';

export interface MemoStore {
  readonly get: (callId: number) => MemoState;
  readonly subscribe: (listener: () => void) => () => void;
  readonly edit: (callId: number, text: string) => void;
  // 입력 칸을 떠나면 쉼을 기다리지 않고 바로 저장한다.
  readonly flush: (callId: number) => void;
  // 탭이 아닌 자리(수신 기록의 상세 칸 · 검색)에서 통화를 보는 동안 그 메모를 쥔다. memo 는 서버가 준 것이다.
  // 목록의 한 줄처럼 글만 아는 자리에서는 글을 넘긴다(누가 언제 썼는지는 모른다).
  // 돌려주는 함수를 부르면 놓는다 — 저장이 끝난 뒤에.
  readonly keep: (callId: number, memo: CallMemo | string | null) => () => void;
  // 저장될 때마다 알린다. 목록의 그 줄에 옮겨 적는 데 쓴다. 지웠으면 memo 가 null 이다.
  readonly onSaved: (listener: SavedListener) => () => void;
}

export type SavedListener = (callId: number, memo: CallMemo | null) => void;

export interface MemoStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
  readonly tabs: CallTabsStore;
}

// 서버가 받는 가장 긴 메모.
export const MEMO_MAX_LENGTH = 2000;
// 입력을 이만큼 쉬면(또는 칸을 떠나면) 저장한다. 저장 단추는 없다. 저장마다 서버가 메모 기록을 남기고
// 그 통화를 쥔 모든 자리에 알리므로, 한글을 치는 동안 글자마다 저장하지 않게 넉넉히 쉰다.
export const MEMO_SAVE_DELAY_MS = 2_000;
export const MEMO_RETRY_MS = 5_000;

type Timer = ReturnType<typeof setTimeout> | undefined;

interface Entry {
  state: MemoState;
  // 서버에 있는 글. 지금 글과 같으면 저장할 것이 없다.
  saved: string;
  // 상담사가 손댄 횟수. 서버에 물어본 사이에 손댔으면 그 답은 버린다 — 늦게 온 메모로 쓴 글을 덮지 않는다.
  edits: number;
  // 서버에 물어본 횟수. 답이 뒤바뀌어 와도 마지막에 물은 것만 쓴다.
  asked: number;
  saving: boolean;
  // 저장을 기다리는 타이머(입력 뒤의 짧은 쉼 · 실패 뒤의 재시도).
  saveTimer: Timer;
  loadTimer: Timer;
}

// 열려 있는 통화의 메모를 쥐고 있는다. 입력하는 대로 저장하고, 저장하지 못한 글은 저장될 때까지 놓지 않는다
// (탭을 닫아도). 화면이 아니라 여기서 저장하므로 탭을 옮기거나 다른 화면에 가도 저장이 끊기지 않는다.
export function createMemoStore(options: MemoStoreOptions): MemoStore {
  const { api, auth, live, tabs } = options;
  const listeners = new Set<() => void>();
  const savedListeners = new Set<SavedListener>();
  const entries = new Map<number, Entry>();
  let open = new Set<number>();
  // 탭마다 마지막으로 본 내용(울림 카드 · 지난 통화의 상세)과 그때 앞에 나와 있던 탭. 무엇이 바뀌었는지 알아보는 데 쓴다.
  let shown = new Map<number, unknown>();
  let front: number | null = null;
  // 탭이 아닌 자리에서 보고 있는 통화와, 보고 있는 자리의 수.
  const kept = new Map<number, number>();

  function emit(): void {
    for (const listener of listeners) {
      listener();
    }
  }

  function update(entry: Entry, changes: Partial<MemoState>): void {
    entry.state = { ...entry.state, ...changes };
    emit();
  }

  function isSettled(entry: Entry): boolean {
    return !entry.saving && entry.saveTimer === undefined && entry.state.text === entry.saved;
  }

  // 아무도 보지 않는 메모는 저장이 끝났으면 놓는다. 다시 열면 서버의 것을 새로 받는다.
  function release(callId: number, entry: Entry): void {
    if (!open.has(callId) && !kept.has(callId) && isSettled(entry)) {
      clearTimeout(entry.loadTimer);
      entries.delete(callId);
    }
  }

  function saveLater(callId: number, entry: Entry, delay: number): void {
    clearTimeout(entry.saveTimer);
    entry.saveTimer = setTimeout(() => {
      entry.saveTimer = undefined;
      void save(callId, entry);
    }, delay);
  }

  async function save(callId: number, entry: Entry): Promise<void> {
    // 보내는 중이면 그 답이 온 뒤에 이어서 본다. 한 통화에 저장 요청을 둘 띄우면 늦게 간 옛 글이 이길 수 있다.
    if (entry.saving) {
      return;
    }
    const { text } = entry.state;
    if (text === entry.saved) {
      update(entry, { status: entry.state.savedAt === null ? 'idle' : 'saved' });
      release(callId, entry);
      return;
    }
    entry.saving = true;
    try {
      const memo = await api.calls.writeMemo(callId, text);
      if (entries.get(callId) !== entry) {
        return;
      }
      entry.saving = false;
      entry.saved = text;
      for (const listener of savedListeners) {
        listener(callId, memo);
      }
      const saved: Partial<MemoState> = {
        savedAt: memo?.updatedAt ?? live.now(),
        savedBy: memo === null ? null : { userId: memo.updatedByUserId, name: memo.updatedByName },
      };
      if (entry.state.text === text) {
        update(entry, { ...saved, status: 'saved' });
        release(callId, entry);
      } else {
        // 보내는 사이에 더 썼다. 쉬는 중이 아니면 바로 이어서 저장한다.
        update(entry, saved);
        if (entry.saveTimer === undefined) {
          void save(callId, entry);
        }
      }
    } catch (error) {
      if (entries.get(callId) !== entry) {
        return;
      }
      entry.saving = false;
      // 보내는 사이에 더 썼으면 곧 그 글로 다시 저장한다. 그때 결과를 알린다.
      if (entry.saveTimer !== undefined) {
        return;
      }
      update(entry, { status: 'failed' });
      if (worthRetrying(error)) {
        saveLater(callId, entry, MEMO_RETRY_MS);
      }
    }
  }

  // 서버의 메모를 받아 와 맞춘다. 울림 카드에는 메모가 실려 오지 않고, 열어 둔 동안 다른 상담사가 썼을 수도 있다 —
  // 옛 글(빈 칸)을 보인 채로 두면 거기에 쓴 글이 그 메모를 덮어쓴다(통화 1건에 메모는 하나다).
  // 물어본 사이에 손댔거나 더 늦게 물은 것이 있으면 이 답은 버린다.
  async function load(callId: number, entry: Entry): Promise<void> {
    clearTimeout(entry.loadTimer);
    entry.asked += 1;
    const { asked, edits } = entry;
    const waiting = (): boolean =>
      entries.get(callId) === entry && entry.asked === asked && entry.edits === edits;
    try {
      const { memo } = await api.calls.get(callId);
      if (waiting() && isSettled(entry) && !sameMemo(entry.state, memo)) {
        entry.saved = memo?.content ?? '';
        update(entry, fromServer(memo));
      }
    } catch (error) {
      if (waiting() && worthRetrying(error)) {
        entry.loadTimer = setTimeout(() => {
          void load(callId, entry);
        }, MEMO_RETRY_MS);
      }
    }
  }

  // known 은 서버가 준 메모다(지난 통화의 상세에 실려 온다). 글만 알면 글이다. undefined 면 받아 온다.
  function hold(callId: number, known?: CallMemo | string | null): void {
    const entry: Entry = {
      state: typeof known === 'string' ? { ...EMPTY, text: known } : fromServer(known ?? null),
      saved: typeof known === 'string' ? known : (known?.content ?? ''),
      edits: 0,
      asked: 0,
      saving: false,
      saveTimer: undefined,
      loadTimer: undefined,
    };
    entries.set(callId, entry);
    if (known === undefined) {
      void load(callId, entry);
    }
  }

  // 이미 쥐고 있는 메모를 서버의 것으로 맞춘다. 쓰는 중(저장할 글이 남았음)이면 건드리지 않는다.
  // fresh 는 방금 서버에서 받은 메모다. 우리가 아는 것보다 새것이면 바로 쓰고, 그 밖에는 서버에 물어본다 —
  // 글만 알거나 더 오래된 것으로는 지금 서버에 무엇이 있는지 알 수 없다.
  function resync(callId: number, entry: Entry, fresh?: CallMemo | string | null): void {
    if (!isSettled(entry)) {
      return;
    }
    if (
      typeof fresh === 'string'
        ? fresh === entry.saved
        : fresh !== undefined && sameMemo(entry.state, fresh)
    ) {
      return;
    }
    if (
      typeof fresh === 'object' &&
      fresh !== null &&
      fresh.updatedAt.getTime() > (entry.state.savedAt?.getTime() ?? 0)
    ) {
      clearTimeout(entry.loadTimer);
      entry.asked += 1;
      entry.saved = fresh.content;
      update(entry, fromServer(fresh));
      return;
    }
    void load(callId, entry);
  }

  function followTabs(): void {
    const { tabs: list, activeId } = tabs.getState();
    const next = new Map<number, unknown>();
    for (const tab of list) {
      const content = tab.kind === 'live' ? tab.mine : tab.detail;
      next.set(tab.callId, content);
      const entry = entries.get(tab.callId);
      const changed = shown.get(tab.callId) !== content;
      const cameFront = tab.callId === activeId && activeId !== front;
      if (entry === undefined) {
        if (tab.kind === 'live') {
          hold(tab.callId);
        } else if (tab.detail !== null) {
          hold(tab.callId, tab.detail.memo);
        }
      } else if (tab.kind === 'past' && changed && tab.detail !== null) {
        // 새로 받은 상세다(다시 받았거나, 고친 뒤 서버가 준 것).
        resync(tab.callId, entry, tab.detail.memo);
      } else if ((tab.kind === 'live' && changed) || cameFront) {
        // 통화가 달라졌거나(넘어감 · 받음 · 끝남 · 고침) 탭이 앞으로 나왔다. 그 사이 다른 상담사가 썼을 수 있다.
        resync(tab.callId, entry);
      }
    }
    shown = next;
    front = activeId;
    open = new Set(next.keys());
    for (const [callId, entry] of entries) {
      release(callId, entry);
    }
  }

  function reset(): void {
    for (const entry of entries.values()) {
      clearTimeout(entry.saveTimer);
      clearTimeout(entry.loadTimer);
    }
    entries.clear();
    open = new Set();
    shown = new Map();
    front = null;
    kept.clear();
    emit();
  }

  tabs.subscribe(followTabs);
  auth.subscribe(() => {
    // 다음에 로그인하는 사람의 이름으로 앞사람의 글이 저장되지 않게 비운다.
    if (auth.getState().status !== 'signed-in') {
      reset();
    }
  });
  followTabs();

  return {
    get: (callId) => entries.get(callId)?.state ?? EMPTY,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    edit: (callId, text) => {
      const entry = entries.get(callId);
      if (entry === undefined || text.length > MEMO_MAX_LENGTH) {
        return;
      }
      entry.edits += 1;
      clearTimeout(entry.loadTimer);
      update(entry, { text, status: 'saving' });
      saveLater(callId, entry, MEMO_SAVE_DELAY_MS);
    },
    flush: (callId) => {
      const entry = entries.get(callId);
      if (entry?.saveTimer === undefined) {
        return;
      }
      clearTimeout(entry.saveTimer);
      entry.saveTimer = undefined;
      void save(callId, entry);
    },
    keep: (callId, memo) => {
      kept.set(callId, (kept.get(callId) ?? 0) + 1);
      const held = entries.get(callId);
      if (held === undefined) {
        hold(callId, memo);
      } else {
        // 탭으로도 열려 있는 통화다. 탭을 연 때의 메모로 굳어 있지 않게 서버의 것으로 맞춘다.
        resync(callId, held, memo);
      }
      emit();
      let keeping = true;
      return () => {
        if (!keeping) {
          return;
        }
        keeping = false;
        const left = (kept.get(callId) ?? 1) - 1;
        if (left > 0) {
          kept.set(callId, left);
        } else {
          kept.delete(callId);
        }
        const entry = entries.get(callId);
        if (entry !== undefined) {
          release(callId, entry);
        }
      };
    },
    onSaved: (listener) => {
      savedListeners.add(listener);
      return () => {
        savedListeners.delete(listener);
      };
    },
  };
}

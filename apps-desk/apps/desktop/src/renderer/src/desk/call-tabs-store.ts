import { phaseOf } from '../live/live-data';

import type { AuthStore } from '../app/auth-store';
import type { MyCard } from '../live/live-data';
import type { LiveStore } from '../live/live-store';
import type { Api, CallDetail, CallSummary } from '@desk/api';

// 통화 칸의 탭 하나.
export type CallTab =
  // 내 자리에서 울린 통화. 통화가 끝나도 상담사가 닫을 때까지 남는다.
  | { readonly kind: 'live'; readonly callId: number; readonly mine: MyCard }
  // 목록에서 골라 연 지난 통화. detail 이 null 이면 받아 오는 중이다(failed 면 못 받았다).
  | {
      readonly kind: 'past';
      readonly callId: number;
      // 목록의 한 줄. 상세를 받아 오는 동안 탭 이름을 여기서 읽는다.
      readonly summary: CallSummary | null;
      readonly detail: CallDetail | null;
      readonly failed: boolean;
    };

export interface CallTabsState {
  readonly tabs: readonly CallTab[];
  // 앞에 나와 있는 탭. 탭이 없으면 null 이다(대기 화면).
  readonly activeId: number | null;
}

export interface CallTabsStore {
  readonly getState: () => CallTabsState;
  readonly subscribe: (listener: () => void) => () => void;
  // 통화를 탭으로 열고 앞으로 가져온다. 닫아 둔 울림 카드면 다시 열고, 카드가 없으면 지난 통화로 받아 온다.
  // summary 는 목록에서 골랐을 때의 그 줄이다.
  readonly open: (callId: number, summary?: CallSummary | null) => void;
  readonly select: (callId: number) => void;
  readonly close: (callId: number) => void;
  // 다음(1) · 이전(-1) 탭으로. 끝에서 처음으로 돈다.
  readonly step: (direction: 1 | -1) => void;
  // 못 받아 온 지난 통화를 다시 받는다.
  readonly reload: (callId: number) => void;
  // 이 탭만 남기고 모두 닫는다.
  readonly closeOthers: (callId: number) => void;
  // 지난 통화를 고친 뒤(브랜드 · 받은 사람) 서버가 준 새 상세로 바꾼다.
  readonly replaceDetail: (detail: CallDetail) => void;
}

export interface CallTabsStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  readonly live: LiveStore;
}

type PastTab = Extract<CallTab, { kind: 'past' }>;

function mark(ids: Set<number>, id: number, on: boolean): void {
  if (on) {
    ids.add(id);
  } else {
    ids.delete(id);
  }
}

// 다시 그릴 필요가 없는지 본다: 같은 통화의 같은 내용인가.
function sameTab(a: CallTab, b: CallTab | undefined): boolean {
  if (a.kind === 'live') {
    return b?.kind === 'live' && a.mine === b.mine;
  }
  return (
    b?.kind === 'past' && a.callId === b.callId && a.detail === b.detail && a.failed === b.failed
  );
}

// 통화 칸에 열려 있는 탭을 쥐고 있는다. 화면을 옮겼다 돌아와도 탭이 남도록 화면 밖에 둔다.
export function createCallTabsStore(options: CallTabsStoreOptions): CallTabsStore {
  const { api, auth, live } = options;
  const listeners = new Set<() => void>();
  let state: CallTabsState = { tabs: [], activeId: null };
  // 열린 탭의 통화 번호, 열린 순서대로.
  let order: number[] = [];
  let activeId: number | null = null;
  const past = new Map<number, PastTab>();
  // 상담사가 닫은 울림 카드. 다시 연결돼 카드가 다시 와도 되살리지 않는다.
  const closed = new Set<number>();
  // 지금 내 자리에서 울리고 있는 통화와 내가 받아 통화 중인 통화. 울리기 시작한 순간 · 받은 순간을 알아보는 데 쓴다.
  const ringing = new Set<number>();
  const talking = new Set<number>();

  function cards(): Map<number, MyCard> {
    return new Map(live.getState().cards.map((mine) => [mine.card.callId, mine]));
  }

  function emit(): void {
    const mine = cards();
    order = order.filter((id) => mine.has(id) || past.has(id));
    if (activeId !== null && !order.includes(activeId)) {
      activeId = order.at(-1) ?? null;
    }
    const tabs = order.flatMap<CallTab>((id) => {
      const card = mine.get(id);
      return card === undefined ? (past.get(id) ?? []) : { kind: 'live', callId: id, mine: card };
    });
    const unchanged =
      state.activeId === activeId &&
      state.tabs.length === tabs.length &&
      tabs.every((tab, index) => sameTab(tab, state.tabs[index]));
    if (!unchanged) {
      state = { tabs, activeId };
      for (const listener of listeners) {
        listener();
      }
    }
  }

  function add(callId: number): void {
    if (!order.includes(callId)) {
      order = [...order, callId];
      activeId ??= callId;
    }
  }

  function followLive(): void {
    for (const mine of live.getState().cards) {
      const id = mine.card.callId;
      const phase = phaseOf(mine);
      // 내가 당겨받은 통화는 울린 적 없이 여기서 처음 나타난다.
      const began =
        (phase === 'RINGING' && !ringing.has(id)) || (phase === 'TALKING' && !talking.has(id));
      mark(ringing, id, phase === 'RINGING');
      mark(talking, id, phase === 'TALKING');
      // 울리기 시작하거나 내가 받으면 닫아 둔 것이어도 다시 열고 앞으로 가져온다.
      if (began) {
        closed.delete(id);
        activeId = id;
      }
      if (!closed.has(id)) {
        // 지난 통화로 열어 둔 탭이 있었으면 울림 카드가 그 자리를 넘겨받는다.
        past.delete(id);
        add(id);
      }
    }
    emit();
  }

  // 탭 하나를 목록에서 뺀다. 울림 카드였으면 닫았다고 적어 둔다.
  function forget(callId: number): void {
    order = order.filter((id) => id !== callId);
    past.delete(callId);
    if (cards().has(callId)) {
      closed.add(callId);
    }
  }

  async function load(callId: number): Promise<void> {
    const loaded = await api.calls.get(callId).catch(() => null);
    const tab = past.get(callId);
    if (tab !== undefined) {
      past.set(callId, { ...tab, detail: loaded, failed: loaded === null });
      emit();
    }
  }

  function reset(): void {
    order = [];
    activeId = null;
    past.clear();
    closed.clear();
    ringing.clear();
    talking.clear();
    emit();
  }

  live.subscribe(followLive);
  // 울리던 통화가 내 자리에서 또 울렸다. 닫아 둔 탭이어도 다시 열고 앞으로 가져온다(처음 울릴 때와 같다).
  live.onRing((callId) => {
    if (cards().has(callId)) {
      closed.delete(callId);
      past.delete(callId);
      add(callId);
      activeId = callId;
      emit();
    }
  });
  auth.subscribe(() => {
    // 다음에 로그인하는 사람이 앞사람이 열어 둔 통화를 보지 않게 비운다. 닫아 둔 표시도 같이 지운다 —
    // 같은 통화가 두 사람 자리에서 차례로 울렸을 수 있다.
    if (auth.getState().status !== 'signed-in') {
      reset();
    }
  });
  followLive();

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    open: (callId, summary = null) => {
      if (!order.includes(callId)) {
        closed.delete(callId);
        if (!cards().has(callId)) {
          past.set(callId, { kind: 'past', callId, summary, detail: null, failed: false });
          void load(callId);
        }
        add(callId);
      }
      activeId = callId;
      emit();
    },
    select: (callId) => {
      if (order.includes(callId)) {
        activeId = callId;
        emit();
      }
    },
    close: (callId) => {
      const index = order.indexOf(callId);
      if (index === -1) {
        return;
      }
      forget(callId);
      if (activeId === callId) {
        activeId = order[Math.min(index, order.length - 1)] ?? null;
      }
      emit();
    },
    closeOthers: (callId) => {
      if (!order.includes(callId)) {
        return;
      }
      for (const id of order.filter((each) => each !== callId)) {
        forget(id);
      }
      activeId = callId;
      emit();
    },
    replaceDetail: (detail) => {
      const tab = past.get(detail.callId);
      if (tab !== undefined) {
        past.set(detail.callId, { ...tab, detail, failed: false });
        emit();
      }
    },
    step: (direction) => {
      const index = activeId === null ? -1 : order.indexOf(activeId);
      if (index !== -1 && order.length > 1) {
        activeId = order[(index + direction + order.length) % order.length] ?? activeId;
        emit();
      }
    },
    reload: (callId) => {
      const tab = past.get(callId);
      if (tab !== undefined) {
        past.set(callId, { ...tab, detail: null, failed: false });
        emit();
        void load(callId);
      }
    },
  };
}

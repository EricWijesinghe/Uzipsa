import { createServerClock } from '@desk/api';

import {
  applyMessage,
  applySnapshot,
  dropExpired,
  nextExpiry,
  NO_LIVE_DATA,
  patchCard,
  settleCard,
  staleCardIds,
} from './live-data';

import type { ConnectionStatus } from '../../../shared/bridge';
import type { AuthState, AuthStore } from '../app/auth-store';
import type { LiveData } from './live-data';
import type { Api, CallCard, CallMessage, LiveSnapshot, RealtimeStatus } from '@desk/api';

export interface LiveState extends LiveData {
  // 화면에 보일 연결 상태. 처음 붙는 동안은 idle 이다 — 켤 때마다 "다시 연결하는 중"이 번쩍이지 않게.
  readonly connection: ConnectionStatus;
  // 붙어 있고, 붙은 뒤 서버와 맞췄다. 아니면 목록 · 카드는 끊기기 전 것일 수 있다.
  readonly synced: boolean;
}

export interface LiveStore {
  readonly getState: () => LiveState;
  readonly subscribe: (listener: () => void) => () => void;
  // 서버 시각으로 센 "지금". 경과 시간과 목록에서 빠지는 시점은 PC 시계가 아니라 이것으로 센다.
  readonly now: () => Date;
  // "다시 연결" 단추.
  readonly retry: () => void;
  // 상담사가 방금 고친 칸(브랜드 · 받은 사람)을 내 카드에 바로 반영한다.
  readonly patchCard: (callId: number, changes: Partial<CallCard>) => void;
  // 내 자리에서 울릴 때마다 알린다. 카드의 모습만 봐서는 "울리던 것이 또 울린다"를 알 수 없다 —
  // 끝 신호 없이 다시 걸려 왔거나 그룹을 한 바퀴 돌아온 전화는 계속 울리는 중으로 보인다.
  readonly onRing: (listener: (callId: number) => void) => () => void;
}

export interface LiveStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  // 알림 영역 아이콘에 연결 상태를 알린다.
  readonly setConnectionStatus: (status: ConnectionStatus) => void;
}

// 연결은 붙어 있는데 실시간 목록을 못 받았을 때 다시 받기까지.
const SYNC_RETRY_MS = 3_000;

function connectionOf(auth: AuthState, realtime: RealtimeStatus): ConnectionStatus {
  // 켤 때 서버에 닿지 못했다. 실시간 연결은 로그인한 뒤에야 붙으므로 여기서 따로 본다.
  if (auth.status === 'unreachable') {
    return 'offline';
  }
  if (auth.status !== 'signed-in' || realtime === 'connecting') {
    return 'idle';
  }
  return realtime;
}

// 로그인해 있는 동안 실시간 연결을 붙여 두고, 내 자리 카드와 실시간 통화 목록을 쥐고 있는다.
export function createLiveStore(options: LiveStoreOptions): LiveStore {
  const { api, auth } = options;
  const clock = createServerClock();
  const listeners = new Set<() => void>();
  const ringListeners = new Set<(callId: number) => void>();
  let state: LiveState = { ...NO_LIVE_DATA, connection: 'idle', synced: false };
  let running = false;
  // 실시간 목록을 받아 오는 동안 온 메시지. 온 대로 바로 반영하되(울림을 붙잡아 두지 않는다) 여기에도 적어 둔다 —
  // 받아 온 목록이 그 메시지보다 먼저 만들어진 것이면 메시지가 덮어쓰이므로, 목록을 반영한 뒤 다시 얹는다.
  let duringSync: CallMessage[] | null = null;
  let syncing: AbortController | null = null;
  let syncTimer: ReturnType<typeof setTimeout> | undefined;
  let expiryTimer: ReturnType<typeof setTimeout> | undefined;

  function set(next: Partial<LiveState>): void {
    state = { ...state, ...next };
    for (const listener of listeners) {
      listener();
    }
  }

  function expireLater(): void {
    clearTimeout(expiryTimer);
    const next = nextExpiry(state);
    if (next !== null) {
      expiryTimer = setTimeout(
        () => {
          update(dropExpired(state, clock.now()));
        },
        Math.max(0, next.getTime() - clock.now().getTime()),
      );
    }
  }

  function update(data: LiveData): void {
    if (data.calls !== state.calls || data.cards !== state.cards) {
      set({ calls: data.calls, cards: data.cards });
    }
    expireLater();
  }

  function showConnection(): void {
    const connection = connectionOf(auth.getState(), api.realtime.getStatus());
    if (connection !== state.connection) {
      set({ connection });
      options.setConnectionStatus(connection);
    }
  }

  function cancelSync(): void {
    syncing?.abort();
    syncing = null;
    clearTimeout(syncTimer);
  }

  // 끊긴 동안 끝난 통화의 카드는 결과를 따로 물어 맞춘다. 못 받으면 다음에 맞출 때 다시 본다.
  async function settle(callId: number): Promise<void> {
    const detail = await api.calls.get(callId).catch(() => null);
    if (detail !== null && running) {
      update(settleCard(state, detail));
    }
  }

  function adopt(snapshot: LiveSnapshot): void {
    clock.sync(snapshot.serverTime);
    const stale = staleCardIds(state, snapshot);
    // 받아 온 목록보다 먼저 만들어진 메시지는 그 목록에 이미 들어 있다.
    const data = (duringSync ?? [])
      .filter((message) => message.serverTime.getTime() >= snapshot.serverTime.getTime())
      .reduce(applyMessage, applySnapshot(state, snapshot));
    duringSync = null;
    set({ calls: data.calls, cards: data.cards, synced: true });
    expireLater();
    for (const callId of stale) {
      void settle(callId);
    }
  }

  async function sync(): Promise<void> {
    const attempt = new AbortController();
    syncing = attempt;
    // 이 요청보다 먼저 온 메시지는 받아 올 목록에 들어 있다.
    duringSync = [];
    try {
      const snapshot = await api.calls.live({ signal: attempt.signal });
      if (!attempt.signal.aborted) {
        adopt(snapshot);
      }
    } catch {
      if (!attempt.signal.aborted) {
        syncTimer = setTimeout(() => {
          void sync();
        }, SYNC_RETRY_MS);
      }
    }
  }

  api.realtime.onOpen(() => {
    cancelSync();
    void sync();
  });

  api.realtime.onMessage((message) => {
    duringSync?.push(message);
    clock.sync(message.serverTime);
    update(applyMessage(state, message));
    if (message.type === 'CALL_RING') {
      for (const listener of ringListeners) {
        listener(message.payload.callId);
      }
    }
  });

  api.realtime.onStatus((status) => {
    if (status !== 'online') {
      cancelSync();
      duringSync = null;
      if (state.synced) {
        set({ synced: false });
      }
    }
    showConnection();
  });

  function follow(): void {
    const signedIn = auth.getState().status === 'signed-in';
    if (signedIn && !running) {
      running = true;
      api.realtime.start();
    } else if (!signedIn && running) {
      running = false;
      api.realtime.stop();
      clearTimeout(expiryTimer);
      // 다음에 로그인하는 사람이 앞사람의 카드를 보지 않게 비운다.
      set({ ...NO_LIVE_DATA, synced: false });
    }
    showConnection();
  }

  auth.subscribe(follow);
  follow();

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    now: clock.now,
    retry: () => {
      if (auth.getState().status === 'unreachable') {
        void auth.retry();
      } else {
        api.realtime.retryNow();
      }
    },
    patchCard: (callId, changes) => {
      update(patchCard(state, callId, changes));
    },
    onRing: (listener) => {
      ringListeners.add(listener);
      return () => {
        ringListeners.delete(listener);
      };
    },
  };
}

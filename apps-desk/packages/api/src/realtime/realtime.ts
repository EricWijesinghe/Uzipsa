import { z } from 'zod';

import { camelKeys } from '../http/keys';
import { parseCallMessage } from '../schema/call-message';

import type { SessionControl } from '../auth/session';
import type { HttpClient } from '../http/client';
import type { CallMessage } from '../schema/call-message';

// 우집사 서버의 실시간 연결(/v1/ws)에 붙는 어댑터. 상담 데스크가 쓰던 STOMP 구독(/user/queue/calls ·
// /topic/calls/live) 대신, 서버가 모든 직원에게 보내는 {"type":"desk.call","data":{…}} 프레임을 받아
// 상담 데스크의 메시지(CallMessage)로 바꾼다. 울림 카드(CALL_*)는 data.to_staff 가 나인 것만 받는다.

// 붙지 않았거나 끊긴 동안 쓰는 소켓의 모양. 브라우저의 WebSocket 을 감싸 쓰고, 테스트는 가짜를 넣는다.
export interface RealtimeSocket {
  onopen: (() => void) | null;
  onmessage: ((data: unknown) => void) | null;
  onclose: ((code: number) => void) | null;
  readonly close: () => void;
}

// idle: 붙으라고 한 적 없다(로그인 전). connecting: 처음 붙는 중.
// reconnecting: 끊겨서 다시 붙는 중. offline: 한참 못 붙었다 — 그래도 뒤에서 계속 해 본다.
export type RealtimeStatus = 'idle' | 'connecting' | 'online' | 'reconnecting' | 'offline';

// 붙지 못했거나 끊긴 까닭. 화면에는 보이지 않고, 자리에서 생긴 문제를 따져 볼 때 남겨 둔다.
export type RealtimeFailure =
  // 소켓이 닫혔다. opened 가 거짓이면 붙어 보지도 못하고 닫힌 것이다.
  | { readonly kind: 'closed'; readonly code: number | null; readonly opened: boolean }
  // 서버가 연결을 거절했다(세션이 끝남 등, 1008).
  | { readonly kind: 'refused'; readonly message: string | null }
  // 소켓을 만들지 못했다(주소 · 보안 정책).
  | { readonly kind: 'socket' }
  // 붙을 때 쓸 입장권을 받지 못했다.
  | { readonly kind: 'token'; readonly error: unknown };

export interface Realtime {
  readonly getStatus: () => RealtimeStatus;
  readonly onStatus: (listener: (status: RealtimeStatus) => void) => () => void;
  readonly onFailure: (listener: (failure: RealtimeFailure) => void) => () => void;
  // 붙을 때마다(처음이든 다시든), 그리고 서버가 "놓친 것이 있다"(resync)고 할 때 부른다.
  // 놓친 것은 이때 실시간 목록 API 로 따라잡는다.
  readonly onOpen: (listener: () => void) => () => void;
  readonly onMessage: (listener: (message: CallMessage) => void) => () => void;
  // 로그인한 뒤에 부른다. 끊겨도 stop 을 부르기 전까지 스스로 다시 붙는다. 로그아웃되면 스스로 멈춘다.
  readonly start: () => void;
  readonly stop: () => void;
  // 기다리지 않고 지금 다시 붙어 본다("다시 연결" 단추).
  readonly retryNow: () => void;
}

export interface RealtimeOptions {
  // 서버 주소("https://호스트"). 여기서 ws · wss 주소를 만든다.
  readonly baseUrl: string;
  readonly session: SessionControl;
  readonly http: HttpClient;
  readonly createSocket?: ((url: string) => RealtimeSocket) | undefined;
}

export const REALTIME_PATH = '/v1/ws';
export const TICKET_PATH = '/v1/realtime/ticket';
// 서버가 데스크에 보내는 프레임의 종류. 나머지 종류(예약 · 채팅 등)는 데스크와 상관없어 버린다.
export const DESK_FRAME = 'desk.call';
const RESYNC_FRAME = 'resync';
// 다시 붙기까지 기다리는 시간. 끝까지 가면 마지막 값으로 계속 해 본다 —
// 멈추면 상담사가 단추를 누를 때까지 울림을 못 받는다.
export const RETRY_DELAYS_MS: readonly number[] = [1_000, 2_000, 4_000, 8_000, 15_000, 30_000];
// 이만큼 못 붙으면 "연결 끊김"으로 알린다.
export const OFFLINE_AFTER_MS = 30_000;

// 붙자마자 다시 끊기는 연결은 붙은 것으로 치지 않는다. 그때마다 기다리는 시간을 처음으로 되돌리면 1초마다 두드리게 된다.
const STABLE_AFTER_MS = 10_000;
// 서버가 그 사람의 연결을 끊을 때 쓰는 코드(세션 끝 · 계정 중지).
const CLOSE_POLICY_VIOLATION = 1008;

const ticketSchema = z.object({ ticket: z.string().min(1) });
const frameSchema = z.object({ type: z.string(), data: z.unknown().optional() });

type Timer = ReturnType<typeof setTimeout> | undefined;

export function realtimeUrl(baseUrl: string, ticket: string): string {
  // REST 주소와 같은 규칙으로 끝의 / 를 뗀다. 남겨 두면 //v1/ws 가 되어 서버가 받지 않는다.
  const url = new URL(`${baseUrl.replace(/\/+$/, '')}${REALTIME_PATH}`);
  url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
  url.searchParams.set('ticket', ticket);
  return url.href;
}

// failures 번 연달아 못 붙었을 때 다음 시도까지 기다릴 시간.
export function retryDelay(failures: number): number {
  return RETRY_DELAYS_MS[Math.min(failures, RETRY_DELAYS_MS.length) - 1] ?? OFFLINE_AFTER_MS;
}

// 브라우저의 WebSocket 을 데스크가 쓰는 작은 모양으로 감싼다.
export function browserSocket(url: string): RealtimeSocket {
  const ws = new WebSocket(url);
  const socket: RealtimeSocket = {
    onopen: null,
    onmessage: null,
    onclose: null,
    close: () => {
      ws.close();
    },
  };
  ws.onopen = () => {
    socket.onopen?.();
  };
  ws.onmessage = (event) => {
    socket.onmessage?.(event.data);
  };
  ws.onclose = (event) => {
    socket.onclose?.(event.code);
  };
  return socket;
}

// 서버 프레임 하나를 데스크 메시지로. 데스크와 상관없거나 남의 자리 것이면 null, resync 면 'resync'.
export function deskMessage(text: unknown, me: string | null): CallMessage | 'resync' | null {
  if (typeof text !== 'string') {
    return null;
  }
  let json: unknown;
  try {
    json = JSON.parse(text);
  } catch {
    return null;
  }
  const frame = frameSchema.safeParse(json);
  if (!frame.success) {
    return null;
  }
  if (frame.data.type === RESYNC_FRAME) {
    return 'resync';
  }
  if (frame.data.type !== DESK_FRAME) {
    return null;
  }
  const data = camelKeys(frame.data.data);
  if (typeof data !== 'object' || data === null) {
    return null;
  }
  const { toStaff, ...message } = data as Record<string, unknown>;
  // 울림 카드는 그 자리 직원에게만 간 것이다(서버는 모든 직원 소켓에 보내고, 받는 쪽이 고른다).
  if (toStaff !== undefined && toStaff !== null && toStaff !== me) {
    return null;
  }
  const parsed = parseCallMessage(JSON.stringify(message));
  return parsed.kind === 'message' ? parsed.message : null;
}

function listenersOf<Listener>(): {
  readonly add: (listener: Listener) => () => void;
  readonly each: (call: (listener: Listener) => void) => void;
} {
  const listeners = new Set<Listener>();
  return {
    add: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    each: (call) => {
      for (const listener of listeners) {
        call(listener);
      }
    },
  };
}

// shortcut: 죽은 연결(잠든 PC · 빠진 랜선)은 브라우저가 닫힘을 알릴 때에야 안다 — 서버의 ping 에는 브라우저가
// 스스로 답하고 화면은 볼 수 없다. 울림을 놓친 자리가 나오면 서버에 데스크용 하트비트 프레임을 더해 쓴다.
export function createRealtime(options: RealtimeOptions): Realtime {
  const { session, http } = options;
  const createSocket = options.createSocket ?? browserSocket;
  const statusListeners = listenersOf<(status: RealtimeStatus) => void>();
  const openListeners = listenersOf<() => void>();
  const messageListeners = listenersOf<(message: CallMessage) => void>();
  const failureListeners = listenersOf<(failure: RealtimeFailure) => void>();

  let status: RealtimeStatus = 'idle';
  let wanted = false;
  // 시도마다 올린다. 늦게 돌아온 옛 시도의 콜백을 버리는 데 쓴다.
  let generation = 0;
  let socket: RealtimeSocket | null = null;
  let trying = false;
  // 붙어 있지 않은 지 OFFLINE_AFTER_MS 가 지났다.
  let downLong = false;
  let failures = 0;
  let retryTimer: Timer;
  let offlineTimer: Timer;
  let stableTimer: Timer;

  function setStatus(next: RealtimeStatus): void {
    if (status === next) {
      return;
    }
    status = next;
    statusListeners.each((listener) => {
      listener(next);
    });
  }

  function tell(failure: RealtimeFailure): void {
    failureListeners.each((listener) => {
      listener(failure);
    });
  }

  function discard(): void {
    generation += 1;
    trying = false;
    const old = socket;
    socket = null;
    old?.close();
  }

  // 붙어 있지 않게 된 때부터 센다. 그 사이의 시도가 몇 번이든 다시 세지 않는다.
  function armOffline(): void {
    clearTimeout(offlineTimer);
    downLong = false;
    offlineTimer = setTimeout(() => {
      downLong = true;
      if (status === 'connecting' || status === 'reconnecting') {
        setStatus('offline');
      }
    }, OFFLINE_AFTER_MS);
  }

  // 시도가 실패했거나 붙어 있던 연결이 끊겼다.
  function down(): void {
    clearTimeout(stableTimer);
    socket = null;
    trying = false;
    if (status === 'online') {
      armOffline();
    }
    failures += 1;
    setStatus(downLong ? 'offline' : 'reconnecting');
    clearTimeout(retryTimer);
    retryTimer = setTimeout(() => {
      void connect();
    }, retryDelay(failures));
  }

  function caughtUp(): void {
    openListeners.each((listener) => {
      listener();
    });
  }

  function receive(text: unknown): void {
    const message = deskMessage(text, session.subject());
    if (message === 'resync') {
      caughtUp();
    } else if (message !== null) {
      messageListeners.each((listener) => {
        listener(message);
      });
    }
  }

  function up(): void {
    trying = false;
    clearTimeout(offlineTimer);
    stableTimer = setTimeout(() => {
      failures = 0;
    }, STABLE_AFTER_MS);
    setStatus('online');
    caughtUp();
  }

  function open(id: number, ticket: string): void {
    let opened = false;
    let next: RealtimeSocket;
    try {
      next = createSocket(realtimeUrl(options.baseUrl, ticket));
    } catch {
      tell({ kind: 'socket' });
      down();
      return;
    }
    socket = next;
    next.onopen = () => {
      if (id === generation) {
        opened = true;
        up();
      }
    };
    next.onmessage = (data) => {
      if (id === generation) {
        receive(data);
      }
    };
    next.onclose = (code) => {
      if (id !== generation) {
        return;
      }
      // 1008: 서버가 세션을 끊었다. 다음 입장권을 받을 때 갱신이 거절되면 세션이 끝나 로그인 창으로 간다.
      tell(
        code === CLOSE_POLICY_VIOLATION
          ? { kind: 'refused', message: 'session ended' }
          : { kind: 'closed', code, opened },
      );
      down();
    };
  }

  async function connect(): Promise<void> {
    generation += 1;
    const id = generation;
    trying = true;
    clearTimeout(retryTimer);
    try {
      // 입장권은 30초 안에 한 번만 쓴다. 다시 붙을 때마다 새로 받는다.
      const { ticket } = await http.post(TICKET_PATH, ticketSchema);
      if (id === generation && wanted) {
        open(id, ticket);
      }
    } catch (error) {
      // 입장권을 못 받았다(서버에 못 닿음). 갱신이 거절된 것이면 세션이 끝나 아래 onSignedOut 이 이미 멈췄다.
      if (id === generation && wanted) {
        tell({ kind: 'token', error });
        down();
      }
    }
  }

  function stop(): void {
    wanted = false;
    clearTimeout(retryTimer);
    clearTimeout(offlineTimer);
    clearTimeout(stableTimer);
    discard();
    failures = 0;
    setStatus('idle');
  }

  session.onSignedOut(stop);

  return {
    getStatus: () => status,
    onStatus: statusListeners.add,
    onFailure: failureListeners.add,
    onOpen: openListeners.add,
    onMessage: messageListeners.add,
    start: () => {
      if (wanted) {
        return;
      }
      wanted = true;
      armOffline();
      setStatus('connecting');
      void connect();
    },
    stop,
    retryNow: () => {
      if (!wanted || status === 'online' || status === 'connecting') {
        return;
      }
      setStatus('reconnecting');
      if (!trying) {
        void connect();
      }
    },
  };
}

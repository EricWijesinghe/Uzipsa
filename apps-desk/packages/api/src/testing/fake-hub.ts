import { snakeKeys } from '../http/keys';

import type { RealtimeSocket } from '../realtime/realtime';

// 테스트에서 우집사 서버의 실시간 연결(/v1/ws)을 흉내 낸다. 실제 소켓처럼 모든 일이 한 박자 늦게(마이크로태스크로) 일어난다.
// 견본 메시지(server-messages.json)는 상담 데스크 때의 모양이라, 보낼 때 서버 프레임({"type":"desk.call","data":…})으로 싼다.

// 가짜 로그인의 직원 id. 견본 토큰 응답(server-responses.json 의 login · tokenRefresh)의 subject 와 같다.
export const FAKE_STAFF_ID = '00000000-0000-7000-8000-000000000002';
// 상담 데스크의 내 자리 울림 큐. 이리로 보낸 것은 나에게 온 카드(to_staff = 나)다.
export const MY_CALLS = '/user/queue/calls';
// 모든 직원이 보는 실시간 목록.
export const LIVE_CALLS = '/topic/calls/live';

// 서버가 카드를 받을 직원을 적는 칸(snake_case 그대로 보낸다).
const TO_STAFF = 'to_staff';
const CLOSE_NORMAL = 1000;
const CLOSE_ABNORMAL = 1006;

// 새 연결을 받는 법. open: 받는다. down: 서버가 꺼져 있다(열리지 않고 닫힌다). silent: 열리지도 닫히지도 않는다.
export type FakeHubMode = 'open' | 'down' | 'silent';

export interface FakeHubConnection {
  readonly url: string;
  readonly isOpen: () => boolean;
}

export interface FakeHubServer {
  readonly createSocket: (url: string) => RealtimeSocket;
  // 지금까지 온 연결 시도 전부(실패한 것 포함).
  readonly connections: readonly FakeHubConnection[];
  readonly openCount: () => number;
  readonly mode: (mode: FakeHubMode) => void;
  // 열린 연결에 데스크 메시지를 보낸다. 받은 연결 수를 돌려준다. to 가 MY_CALLS 면 나에게 온 카드다.
  readonly send: (to: string, message: unknown) => number;
  // 서버 프레임을 글자 그대로 보낸다(resync · 다른 종류 · 깨진 것).
  readonly sendText: (text: string) => number;
  readonly drop: (code?: number) => void;
  // 랜선이 빠진 것처럼 만든다: 아무것도 오가지 않고, 닫아도 닫혔다는 답이 오지 않는다.
  readonly freeze: () => void;
}

interface Link extends FakeHubConnection {
  readonly socket: RealtimeSocket;
  state: 'connecting' | 'open' | 'closed';
  frozen: boolean;
}

export function deskFrame(to: string, message: unknown): string {
  const data = snakeKeys(message) as Record<string, unknown>;
  return JSON.stringify({
    type: 'desk.call',
    data: to === MY_CALLS ? { ...data, [TO_STAFF]: FAKE_STAFF_ID } : data,
  });
}

export function createFakeHubServer(): FakeHubServer {
  const links: Link[] = [];
  let mode: FakeHubMode = 'open';

  function closeFromServer(link: Link, code: number): void {
    if (link.state === 'closed') {
      return;
    }
    link.state = 'closed';
    queueMicrotask(() => {
      link.socket.onclose?.(code);
    });
  }

  function deliver(text: string): number {
    const open = links.filter((link) => link.isOpen());
    for (const link of open) {
      queueMicrotask(() => {
        if (link.isOpen()) {
          link.socket.onmessage?.(text);
        }
      });
    }
    return open.length;
  }

  function createSocket(url: string): RealtimeSocket {
    const accepted = mode;
    const socket: RealtimeSocket = {
      onopen: null,
      onmessage: null,
      onclose: null,
      close: () => {
        if (!link.frozen) {
          closeFromServer(link, CLOSE_NORMAL);
        }
      },
    };
    const link: Link = {
      url,
      socket,
      state: 'connecting',
      frozen: false,
      isOpen: () => link.state === 'open' && !link.frozen,
    };
    links.push(link);
    queueMicrotask(() => {
      if (accepted === 'down') {
        closeFromServer(link, CLOSE_ABNORMAL);
      } else if (accepted === 'open' && link.state === 'connecting') {
        link.state = 'open';
        socket.onopen?.();
      }
    });
    return socket;
  }

  return {
    createSocket,
    connections: links,
    openCount: () => links.filter((link) => link.isOpen()).length,
    mode: (next) => {
      mode = next;
    },
    send: (to, message) => deliver(deskFrame(to, message)),
    sendText: deliver,
    drop: (code = CLOSE_ABNORMAL) => {
      for (const link of links) {
        if (link.state === 'open') {
          closeFromServer(link, code);
        }
      }
    },
    freeze: () => {
      for (const link of links) {
        link.frozen = true;
      }
    },
  };
}

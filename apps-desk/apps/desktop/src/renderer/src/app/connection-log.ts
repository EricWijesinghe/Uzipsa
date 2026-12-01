import { isApiError } from '@desk/api';

import type { LogEntry } from '../../../shared/log';
import type { Api, RealtimeFailure, RealtimeStatus } from '@desk/api';

// 오류에서 연결 기록에 남길 것만 뽑는다: 어떤 실패인지 · HTTP 상태 · 서버의 오류 코드.
// 서버가 준 문구와 요청 내용은 넣지 않는다.
export function describeError(error: unknown): string {
  if (isApiError(error)) {
    return [error.kind, error.status, error.code].filter((part) => part !== null).join(' ');
  }
  return error instanceof Error ? error.name : 'unknown';
}

const STATUS_LABELS: Readonly<Record<RealtimeStatus, string>> = {
  idle: '멈춤',
  connecting: '붙는 중',
  online: '붙음',
  reconnecting: '끊겨서 다시 붙는 중',
  offline: '한참 못 붙음',
};

export function describeRealtimeFailure(failure: RealtimeFailure): string {
  switch (failure.kind) {
    case 'closed':
      return `실시간 연결이 닫힘 code=${String(failure.code)} ${failure.opened ? '붙어 있다가' : '붙기 전에'}`;
    case 'refused':
      return `실시간 연결을 서버가 받아 주지 않음 ${failure.message ?? ''}`.trimEnd();
    case 'socket':
      return '실시간 연결을 만들지 못함';
    case 'token':
      return `실시간 연결에 쓸 토큰을 받지 못함 ${describeError(failure.error)}`;
  }
}

// 서버와의 실시간 연결이 어떻게 바뀌는지, 왜 못 붙는지를 연결 기록에 남긴다. 돌려주는 함수를 부르면 그만 남긴다.
export function logRealtime(
  realtime: Pick<Api['realtime'], 'onStatus' | 'onFailure'>,
  write: (entry: LogEntry) => void,
): () => void {
  const stopStatus = realtime.onStatus((status) => {
    write({ area: 'server', text: `실시간 연결 ${STATUS_LABELS[status]}` });
  });
  const stopFailure = realtime.onFailure((failure) => {
    write({ area: 'server', text: describeRealtimeFailure(failure) });
  });
  return () => {
    stopStatus();
    stopFailure();
  };
}

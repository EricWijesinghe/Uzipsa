import { appendFileSync, mkdirSync, renameSync, statSync } from 'node:fs';
import { join } from 'node:path';

import { toLogLine, withoutQuery } from '../shared/log';

import type { LogArea } from '../shared/log';

export interface ConnectionLogOptions {
  // 기록 파일을 두는 폴더. 없으면 만든다.
  readonly folder: string;
  readonly now?: (() => Date) | undefined;
  // 이보다 커지면 지난 것으로 돌리고 새로 쓴다.
  readonly maxBytes?: number | undefined;
}

export interface ConnectionLog {
  readonly write: (area: LogArea, text: string) => void;
  // 폴더가 없으면 만들고 그 자리를 돌려준다(탐색기로 열 때).
  readonly ensureFolder: () => string;
}

export const LOG_FILE_NAME = 'connection.log';
// 지난 것은 하나만 둔다. 두 파일을 합쳐도 정해 둔 크기의 두 배를 넘지 않는다.
export const OLD_LOG_FILE_NAME = 'connection.old.log';
const MAX_BYTES = 1_000_000;

const AREA_LABELS: Readonly<Record<LogArea, string>> = {
  server: '서버',
  keyphone: '키폰',
  update: '업데이트',
  recording: '녹취',
};

function pad(value: number, length = 2): string {
  return String(value).padStart(length, '0');
}

// 이 PC 의 시각으로 적는다. 자리에서 "몇 시쯤 끊겼다"는 말과 맞춰 본다.
function stamp(date: Date): string {
  const day = `${String(date.getFullYear())}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
  const time = `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
  return `${day} ${time}.${pad(date.getMilliseconds(), 3)}`;
}

// 기록을 못 남겨도(디스크가 찼거나 권한이 없거나) 앱은 멈추지 않는다.
export function createConnectionLog(options: ConnectionLogOptions): ConnectionLog {
  const { folder } = options;
  const now = options.now ?? ((): Date => new Date());
  const maxBytes = options.maxBytes ?? MAX_BYTES;
  const file = join(folder, LOG_FILE_NAME);

  function rotate(): void {
    try {
      if (statSync(file).size >= maxBytes) {
        renameSync(file, join(folder, OLD_LOG_FILE_NAME));
      }
    } catch {
      // 아직 파일이 없다.
    }
  }

  function append(line: string): void {
    try {
      appendFileSync(file, line, 'utf8');
    } catch {
      // 폴더가 없거나 그 사이에 지워졌다. 만들고 한 번 더 해 본다.
      mkdirSync(folder, { recursive: true });
      appendFileSync(file, line, 'utf8');
    }
  }

  return {
    write: (area, text) => {
      try {
        rotate();
        append(`${stamp(now())} [${AREA_LABELS[area]}] ${toLogLine(text)}\n`);
      } catch {
        // 위에 적은 대로 넘어간다.
      }
    },
    ensureFolder: () => {
      try {
        mkdirSync(folder, { recursive: true });
      } catch {
        // 못 만들면 여는 쪽이 없는 폴더라고 알린다.
      }
      return folder;
    },
  };
}

// 화면이 서버에 보낸 요청이 닿지 못한 까닭(net::ERR_…). 사람이 그만둔 요청은 남기지 않는다.
const ABORTED = 'net::ERR_ABORTED';

export interface FailedRequest {
  readonly method: string;
  readonly url: string;
  readonly error: string;
}

export function describeFailedRequest(request: FailedRequest): string | null {
  if (request.error === ABORTED || !/^(?:https?|wss?):/u.test(request.url)) {
    return null;
  }
  return `요청이 닿지 못함 ${request.method} ${withoutQuery(request.url)} ${request.error}`;
}

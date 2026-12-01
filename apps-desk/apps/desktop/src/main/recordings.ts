import {
  closeSync,
  existsSync,
  mkdirSync,
  openSync,
  readdirSync,
  readFileSync,
  readSync,
  renameSync,
  rmSync,
  statSync,
} from 'node:fs';
import { dirname, join } from 'node:path';

import {
  isAudioHead,
  isRecordingFileName,
  matchesRecording,
  parseRecordingName,
  recordingDayFolder,
} from '../shared/recordings';

import { readJsonFile, writeJsonFile } from './json-file';

import type { RecordingQuery } from '../shared/recordings';

export interface RecordingsOptions {
  // 녹취 폴더를 적어 두는 설정 파일.
  readonly settingsFile: string;
  // 따로 고르지 않았을 때의 폴더.
  readonly defaultFolder: string;
}

export interface Recordings {
  readonly getFolder: () => string;
  readonly setFolder: (folder: string) => void;
  // 폴더가 아직 없으면 만든다(폴더를 열어 보일 때).
  readonly ensureFolder: () => string;
  // 그 이름의 파일이 이 PC 의 녹취 폴더에 있으면 그 경로. 없으면 null.
  readonly find: (fileName: string) => string | null;
  // 방금 끝난 통화의 녹음 파일 이름. 아직 없으면 null.
  readonly locate: (query: RecordingQuery) => string | null;
  readonly read: (fileName: string) => Buffer | null;
  // 받아 오는 파일을 잠깐 두는 자리(그 날의 폴더 안). 센트릭스가 붙인 이름이 아니면 null.
  readonly incoming: (fileName: string) => string | null;
  // 받아 둔 것이 소리 파일이면 제 이름으로 바꾼다. 아니면 버리고 무엇을 받았는지(앞머리)를 돌려준다.
  readonly accept: (fileName: string) => Accepted;
}

export type Accepted = { readonly saved: true } | { readonly saved: false; readonly head: string };

// 이보다 큰 파일은 화면에 넘기지 않는다. 한 시간짜리 통화도 이 안에 든다.
const MAX_BYTES = 200 * 1024 * 1024;
// 다 받기 전의 이름. 다 받아 소리 파일로 확인된 뒤에 떼어 낸다 — 받다 만 것이 녹음으로 잡히지 않게.
const PART = '.part';
const HEAD_BYTES = 160;
const HEAD_TEXT_LENGTH = 120;

function readHead(file: string): Uint8Array | null {
  try {
    const descriptor = openSync(file, 'r');
    try {
      const head = new Uint8Array(HEAD_BYTES);
      return head.subarray(0, readSync(descriptor, head, 0, HEAD_BYTES, 0));
    } finally {
      closeSync(descriptor);
    }
  } catch {
    return null;
  }
}

// 소리 대신 받은 것의 앞머리를 기록에 남길 수 있게 다듬는다: 영문 · 기호만 남기고 숫자는 가린다.
function describeHead(head: Uint8Array): string {
  return Array.from(head, (byte) => (byte >= 0x20 && byte < 0x7f ? String.fromCharCode(byte) : ' '))
    .join('')
    .replace(/\s+/gu, ' ')
    .replace(/\d/gu, '#')
    .trim()
    .slice(0, HEAD_TEXT_LENGTH);
}

function isFile(path: string): boolean {
  try {
    return statSync(path).isFile();
  } catch {
    return false;
  }
}

function filesIn(folder: string): string[] {
  try {
    return readdirSync(folder);
  } catch {
    // 그 날의 폴더가 아직 없다.
    return [];
  }
}

// 이 PC 의 녹취 폴더. 파일은 날마다의 폴더(연 / 연월 / 연월일)에 센트릭스가 붙인 이름 그대로 놓인다.
// 녹음 파일은 지우지 않는다. 지우는 것은 받다 만 조각과 소리가 아닌 것으로 드러난 조각뿐이다.
export function createRecordings(options: RecordingsOptions): Recordings {
  function settings(): Readonly<Record<string, unknown>> {
    const saved = readJsonFile(options.settingsFile);
    return typeof saved === 'object' && saved !== null ? { ...saved } : {};
  }

  function getFolder(): string {
    const folder = settings()['recordingFolder'];
    return typeof folder === 'string' && folder !== '' ? folder : options.defaultFolder;
  }

  function find(fileName: string): string | null {
    if (!isRecordingFileName(fileName)) {
      return null;
    }
    const folder = getFolder();
    const name = parseRecordingName(fileName);
    // 날마다의 폴더에 없으면 맨 위 폴더도 본다(손으로 옮겨 둔 파일).
    const candidates = [
      ...(name === null ? [] : [join(folder, ...recordingDayFolder(name.startedAt), fileName)]),
      join(folder, fileName),
    ];
    return candidates.find(isFile) ?? null;
  }

  // 그 이름의 파일이 놓일 자리. 센트릭스가 붙인 이름이어야 그 날의 폴더를 안다.
  function placeOf(fileName: string): string | null {
    const name = isRecordingFileName(fileName) ? parseRecordingName(fileName) : null;
    return name === null
      ? null
      : join(getFolder(), ...recordingDayFolder(name.startedAt), fileName);
  }

  return {
    getFolder,
    find,
    incoming: (fileName) => {
      const file = placeOf(fileName);
      if (file === null) {
        return null;
      }
      try {
        mkdirSync(dirname(file), { recursive: true });
      } catch {
        return null;
      }
      return `${file}${PART}`;
    },
    accept: (fileName) => {
      const file = placeOf(fileName);
      if (file === null) {
        return { saved: false, head: '' };
      }
      const part = `${file}${PART}`;
      const head = readHead(part);
      try {
        if (head !== null && isAudioHead(head)) {
          renameSync(part, file);
          return { saved: true };
        }
        rmSync(part, { force: true });
      } catch {
        // 옮기거나 지우지 못했다. 다음에 다시 받는다.
      }
      return { saved: false, head: head === null ? '' : describeHead(head) };
    },
    setFolder: (folder) => {
      writeJsonFile(options.settingsFile, { ...settings(), recordingFolder: folder });
    },
    ensureFolder: () => {
      const folder = getFolder();
      if (!existsSync(folder)) {
        mkdirSync(folder, { recursive: true });
      }
      return folder;
    },
    locate: (query) => {
      const folder = getFolder();
      // 자정을 넘긴 통화는 받은 날과 끝난 날의 폴더를 둘 다 본다.
      const days = new Set(
        [query.answeredAt, query.endedAt].map((time) =>
          join(folder, ...recordingDayFolder(new Date(time))),
        ),
      );
      const matches = [...days]
        .flatMap(filesIn)
        .map((fileName) => ({ fileName, name: parseRecordingName(fileName) }))
        .flatMap(({ fileName, name }) =>
          name !== null && matchesRecording(name, query) ? [{ fileName, name }] : [],
        );
      // 여럿이면 받은 때와 가장 가까운 것.
      const [closest] = matches.toSorted(
        (one, other) =>
          Math.abs(one.name.startedAt.getTime() - query.answeredAt) -
          Math.abs(other.name.startedAt.getTime() - query.answeredAt),
      );
      return closest?.fileName ?? null;
    },
    read: (fileName) => {
      const file = find(fileName);
      if (file === null) {
        return null;
      }
      try {
        return statSync(file).size > MAX_BYTES ? null : readFileSync(file);
      } catch {
        return null;
      }
    },
  };
}

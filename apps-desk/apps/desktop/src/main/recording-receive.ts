import type { RecordFile } from './centrex-pages';
import type { CentrexBrowser, RecordingFiles } from './recording-fetch-types';

export interface RecordingReceiver {
  // 목록의 파일 가운데 이 PC 에 아직 없는 것을 받는다. alive 가 거짓이 되면(그만두었으면) 멈춘다.
  readonly receiveAll: (listed: readonly RecordFile[], alive: () => boolean) => Promise<void>;
  // 받지 못한 횟수를 잊는다(받기를 처음부터 다시 할 때).
  readonly reset: () => void;
}

// 한 번에 받는 파일 수. 밀린 것이 많아도 여러 차례에 나눠 받는다.
export const FILES_PER_ROUND = 30;
// 한 파일을 받아 보는 횟수. 넘으면 그 파일은 더 받아 보지 않는다 — 받을 수 없는 파일 하나를 끝없이 되풀이하지 않게.
export const TRIES_PER_FILE = 3;

interface Tally {
  readonly saved: number;
  readonly missed: number;
  // 마지막으로 받지 못한 까닭.
  readonly why: string;
}

function messageOf(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

export function createRecordingReceiver(
  browser: Pick<CentrexBrowser, 'download'>,
  files: RecordingFiles,
  log: (text: string) => void,
): RecordingReceiver {
  const failed = new Map<string, number>();

  // 받지 못했으면 그 까닭. 받았으면 null.
  async function receive(file: RecordFile): Promise<string | null> {
    const temp = files.incoming(file.fileName);
    if (temp === null) {
      return '둘 자리를 만들지 못함';
    }
    try {
      await browser.download(file.url, temp);
    } catch (error) {
      // 받다 만 조각을 치운다.
      files.accept(file.fileName);
      return messageOf(error);
    }
    const accepted = files.accept(file.fileName);
    return accepted.saved ? null : `소리 파일이 아님 ${accepted.head}`;
  }

  // 하나씩 차례로 받는다. 한꺼번에 받으면 창 하나에 받기가 겹친다.
  async function receiveFrom(
    wanted: readonly RecordFile[],
    alive: () => boolean,
    tally: Tally,
  ): Promise<Tally | null> {
    const [file, ...rest] = wanted;
    if (file === undefined) {
      return tally;
    }
    const problem = await receive(file);
    if (!alive()) {
      return null;
    }
    if (problem !== null) {
      failed.set(file.fileName, (failed.get(file.fileName) ?? 0) + 1);
    }
    return receiveFrom(
      rest,
      alive,
      problem === null
        ? { ...tally, saved: tally.saved + 1 }
        : { ...tally, missed: tally.missed + 1, why: problem },
    );
  }

  return {
    reset: () => {
      failed.clear();
    },
    receiveAll: async (listed, alive) => {
      const wanted = listed
        .filter((file) => !files.has(file.fileName))
        .filter((file) => (failed.get(file.fileName) ?? 0) < TRIES_PER_FILE)
        .slice(0, FILES_PER_ROUND);
      const tally = await receiveFrom(wanted, alive, { saved: 0, missed: 0, why: '' });
      if (tally === null) {
        return;
      }
      // 파일 이름에는 고객 번호가 들어 있다. 몇 개인지만 남긴다.
      if (tally.saved > 0) {
        log(`녹음 파일 ${String(tally.saved)}개 받음`);
      }
      if (tally.missed > 0) {
        log(`녹음 파일 ${String(tally.missed)}개 받지 못함 ${tally.why}`);
      }
    },
  };
}

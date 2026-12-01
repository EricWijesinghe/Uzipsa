import { beforeEach, describe, expect, it, vi } from 'vitest';

import { createRecordingReceiver, FILES_PER_ROUND, TRIES_PER_FILE } from './recording-receive';

import type { RecordFile } from './centrex-pages';
import type { CentrexBrowser, RecordingFiles } from './recording-fetch-types';
import type { RecordingReceiver } from './recording-receive';

function fileOf(second: number): RecordFile {
  const fileName = `3321-01012345678_202611131337${String(second).padStart(2, '0')}_mix.wav`;
  return {
    fileName,
    url: `https://centrex.uplus.co.kr/premium/PHP/recorddownload.html?filename=${fileName}`,
  };
}

const FIRST = fileOf(1);
const SECOND = fileOf(2);

describe('녹음 파일 받기 — 파일 내려받기', () => {
  const download = vi.fn<CentrexBrowser['download']>();
  const files = {
    has: vi.fn<RecordingFiles['has']>(),
    incoming: vi.fn<RecordingFiles['incoming']>(),
    accept: vi.fn<RecordingFiles['accept']>(),
  };
  const log = vi.fn<(text: string) => void>();
  let receiver: RecordingReceiver;

  beforeEach(() => {
    vi.resetAllMocks();
    files.has.mockReturnValue(false);
    files.incoming.mockImplementation((fileName) => `C:\\녹취\\${fileName}.part`);
    files.accept.mockReturnValue({ saved: true });
    download.mockResolvedValue();
    receiver = createRecordingReceiver({ download }, files, log);
  });

  it('이 PC 에 없는 파일만, 하나씩 차례로 받아 제자리에 놓는다', async () => {
    files.has.mockImplementation((fileName) => fileName === FIRST.fileName);

    await receiver.receiveAll([FIRST, SECOND], () => true);

    expect(download).toHaveBeenCalledExactlyOnceWith(
      SECOND.url,
      `C:\\녹취\\${SECOND.fileName}.part`,
    );
    expect(files.accept).toHaveBeenCalledExactlyOnceWith(SECOND.fileName);
    expect(log).toHaveBeenCalledExactlyOnceWith('녹음 파일 1개 받음');
  });

  it('받을 것이 없으면 기록을 남기지 않는다', async () => {
    files.has.mockReturnValue(true);

    await receiver.receiveAll([FIRST, SECOND], () => true);

    expect(download).not.toHaveBeenCalled();
    expect(log).not.toHaveBeenCalled();
  });

  it('받다가 끊기면 조각을 치우고 다음 파일로 넘어간다. 까닭과 개수만 남기고 파일 이름은 남기지 않는다', async () => {
    download.mockRejectedValueOnce(new Error('받다가 끊김 interrupted'));
    files.accept.mockReturnValueOnce({ saved: false, head: '' });

    await receiver.receiveAll([FIRST, SECOND], () => true);

    expect(files.accept.mock.calls).toStrictEqual([[FIRST.fileName], [SECOND.fileName]]);
    expect(log.mock.calls).toStrictEqual([
      ['녹음 파일 1개 받음'],
      ['녹음 파일 1개 받지 못함 받다가 끊김 interrupted'],
    ]);
    expect(log.mock.calls.flat().join(' ')).not.toContain('01012345678');
  });

  it('소리 대신 다른 것이 오면 받지 못한 것으로 세고 무엇이 왔는지 남긴다', async () => {
    files.accept.mockReturnValue({ saved: false, head: '<script>alert("")</script>' });

    await receiver.receiveAll([FIRST], () => true);

    expect(log).toHaveBeenCalledExactlyOnceWith(
      '녹음 파일 1개 받지 못함 소리 파일이 아님 <script>alert("")</script>',
    );
  });

  it('같은 파일을 세 번 못 받으면 더 받아 보지 않는다. 처음부터 다시 하면 다시 받아 본다', async () => {
    download.mockRejectedValue(new Error('받기가 시작되지 않음'));
    files.accept.mockReturnValue({ saved: false, head: '' });

    // 정해 둔 횟수보다 두 번 더 받아 보라고 한다. 차례로.
    await Array.from({ length: TRIES_PER_FILE + 2 }).reduce<Promise<void>>(async (before) => {
      await before;
      await receiver.receiveAll([FIRST], () => true);
    }, Promise.resolve());
    expect(download).toHaveBeenCalledTimes(TRIES_PER_FILE);

    receiver.reset();
    await receiver.receiveAll([FIRST], () => true);

    expect(download).toHaveBeenCalledTimes(TRIES_PER_FILE + 1);
  });

  it('밀린 것이 많으면 한 번에 정해 둔 수만 받는다', async () => {
    const many = Array.from({ length: FILES_PER_ROUND + 5 }, (_, index) => fileOf(index));

    await receiver.receiveAll(many, () => true);

    expect(download).toHaveBeenCalledTimes(FILES_PER_ROUND);
  });

  it('받는 중에 그만두면 남은 파일을 받지 않고 기록도 남기지 않는다', async () => {
    let alive = true;
    download.mockImplementationOnce(async () => {
      alive = false;
      return Promise.resolve();
    });

    await receiver.receiveAll([FIRST, SECOND], () => alive);

    expect(download).toHaveBeenCalledOnce();
    expect(log).not.toHaveBeenCalled();
  });

  it('둘 자리를 만들지 못하면 받지 않는다', async () => {
    files.incoming.mockReturnValue(null);

    await receiver.receiveAll([FIRST], () => true);

    expect(download).not.toHaveBeenCalled();
    expect(log).toHaveBeenCalledExactlyOnceWith('녹음 파일 1개 받지 못함 둘 자리를 만들지 못함');
  });
});

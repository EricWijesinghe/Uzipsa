import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { createRecordings } from './recordings';

import type { Recordings } from './recordings';

const FILE = '3321-01012345678_20261113133731_mix.wav';
const DAY = ['2026', '202611', '20261113'];

describe('녹취 폴더에 받아 온 파일 놓기', () => {
  let root = '';
  let folder = '';
  let recordings: Recordings;

  beforeEach(() => {
    root = mkdtempSync(join(tmpdir(), 'desk-incoming-'));
    folder = join(root, '녹취');
    recordings = createRecordings({
      settingsFile: join(root, 'settings.json'),
      defaultFolder: folder,
    });
  });

  afterEach(() => {
    rmSync(root, { recursive: true, force: true });
  });

  function incoming(): string {
    const file = recordings.incoming(FILE);
    if (file === null) {
      throw new Error('둘 자리가 없다');
    }
    return file;
  }

  it('받는 동안에는 그 날의 폴더에 다른 이름으로 둔다. 다 받기 전에는 녹음으로 잡히지 않는다', () => {
    const part = incoming();

    expect(part).toBe(join(folder, ...DAY, `${FILE}.part`));
    writeFileSync(part, 'RIFF');
    expect(recordings.find(FILE)).toBeNull();
    expect(
      recordings.locate({
        exten: '3321',
        callerNumber: '01012345678',
        answeredAt: Date.parse('2026-11-13T13:37:00+09:00'),
        endedAt: Date.parse('2026-11-13T13:40:00+09:00'),
      }),
    ).toBeNull();
  });

  it('받은 것이 소리 파일이면 제 이름으로 바꾼다', () => {
    writeFileSync(incoming(), 'RIFF....WAVEfmt 소리');

    expect(recordings.accept(FILE)).toStrictEqual({ saved: true });

    const file = join(folder, ...DAY, FILE);
    expect(recordings.find(FILE)).toBe(file);
    expect(readFileSync(file, 'utf8')).toBe('RIFF....WAVEfmt 소리');
    expect(existsSync(`${file}.part`)).toBe(false);
  });

  it('소리 파일이 아니면 버리고, 무엇을 받았는지를 숫자를 가려 돌려준다', () => {
    const part = incoming();
    writeFileSync(part, '<script>alert("세션 만료 01012345678");\nhistory.back();</script>');

    expect(recordings.accept(FILE)).toStrictEqual({
      saved: false,
      head: '<script>alert(" ###########"); history.back();</script>',
    });
    expect(existsSync(part)).toBe(false);
    expect(recordings.find(FILE)).toBeNull();
  });

  it('받은 것이 없으면(받다가 끊겼으면) 버린 것으로 답한다', () => {
    incoming();

    expect(recordings.accept(FILE)).toStrictEqual({ saved: false, head: '' });
  });

  it('센트릭스가 붙인 이름이 아니거나 경로가 섞인 이름은 둘 자리를 주지 않는다', () => {
    for (const name of ['memo.wav', `..\\${FILE}`, `../${FILE}`, '']) {
      expect(recordings.incoming(name)).toBeNull();
      expect(recordings.accept(name)).toStrictEqual({ saved: false, head: '' });
    }
    expect(existsSync(folder)).toBe(false);
  });
});

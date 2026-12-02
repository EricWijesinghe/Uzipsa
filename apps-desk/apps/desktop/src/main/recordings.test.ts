import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { createRecordings } from './recordings';

import type { Recordings } from './recordings';

// 2026-11-13 13:37:31(한국 시간)에 내선 3882 가 010-1234-5678 과 한 통화의 녹음.
const FILE = '3882-01012345678_20261113133731_mix.wav';
const STARTED = Date.parse('2026-11-13T13:37:31+09:00');
const CALL = {
  exten: '3882',
  callerNumber: '01012345678',
  answeredAt: STARTED - 1000,
  endedAt: STARTED + 191_000,
};

describe('이 PC 의 녹취 폴더', () => {
  let root = '';
  let folder = '';
  let settingsFile = '';
  let recordings: Recordings;

  // 날마다의 폴더(연 / 연월 / 연월일)에 파일을 놓는다.
  function put(fileName: string, day = ['2026', '202611', '20261113'], bytes = 'RIFF'): string {
    const directory = join(folder, ...day);
    mkdirSync(directory, { recursive: true });
    const file = join(directory, fileName);
    writeFileSync(file, bytes);
    return file;
  }

  beforeEach(() => {
    root = mkdtempSync(join(tmpdir(), 'desk-recordings-'));
    folder = join(root, '녹취');
    settingsFile = join(root, 'settings.json');
    recordings = createRecordings({ settingsFile, defaultFolder: folder });
  });

  afterEach(() => {
    rmSync(root, { recursive: true, force: true });
  });

  describe('폴더', () => {
    it('따로 고르지 않았으면 처음 정해 둔 폴더다', () => {
      expect(recordings.getFolder()).toBe(folder);
    });

    it('고른 폴더를 설정 파일에 적어 두고 다음에도 쓴다. 설정 파일의 다른 값은 그대로 둔다', () => {
      writeFileSync(settingsFile, JSON.stringify({ autoStartInitialized: true }));
      const chosen = join(root, '다른 폴더');

      recordings.setFolder(chosen);

      expect(createRecordings({ settingsFile, defaultFolder: folder }).getFolder()).toBe(chosen);
      expect(JSON.parse(readFileSync(settingsFile, 'utf8'))).toStrictEqual({
        autoStartInitialized: true,
        recordingFolder: chosen,
      });
    });

    it('폴더를 열어 보일 때 아직 없으면 만든다', () => {
      expect(existsSync(folder)).toBe(false);

      expect(recordings.ensureFolder()).toBe(folder);

      expect(existsSync(folder)).toBe(true);
    });
  });

  describe('이름으로 찾기', () => {
    it('그 날의 폴더에 있는 파일을 찾는다', () => {
      const file = put(FILE);

      expect(recordings.find(FILE)).toBe(file);
    });

    it('맨 위 폴더에 놓인 파일도 찾는다', () => {
      mkdirSync(folder, { recursive: true });
      writeFileSync(join(folder, '옮겨 둔 녹음.wav'), 'RIFF');

      expect(recordings.find('옮겨 둔 녹음.wav')).toBe(join(folder, '옮겨 둔 녹음.wav'));
    });

    it('없으면 null 이다. 폴더가 아직 없어도 같다', () => {
      expect(recordings.find(FILE)).toBeNull();
    });

    it('경로가 섞인 이름으로는 폴더 밖의 파일을 가리킬 수 없다', () => {
      mkdirSync(folder, { recursive: true });
      writeFileSync(join(root, 'secret.wav'), 'x');

      expect(recordings.find('../secret.wav')).toBeNull();
      expect(recordings.read('../secret.wav')).toBeNull();
      expect(recordings.find('..')).toBeNull();
    });

    it('같은 이름의 폴더는 파일로 치지 않는다', () => {
      mkdirSync(join(folder, FILE), { recursive: true });

      expect(recordings.find(FILE)).toBeNull();
    });
  });

  describe('방금 끝난 통화의 녹음 찾기', () => {
    it('받은 날의 폴더에서 내선 · 상대 번호 · 때가 맞는 파일의 이름을 준다', () => {
      put('3877-01012345678_20261113133731_mix.wav');
      put('3882-01099990000_20261113133731_mix.wav');
      put('3882-01012345678_20261113101500_mix.wav');
      put(FILE);
      put('메모.txt');

      expect(recordings.locate(CALL)).toBe(FILE);
    });

    it('아직 파일이 없으면 null 이다', () => {
      put('3882-01012345678_20261113101500_mix.wav');

      expect(recordings.locate(CALL)).toBeNull();
      expect(recordings.locate({ ...CALL, answeredAt: 0, endedAt: 1000 })).toBeNull();
    });

    it('맞는 파일이 여럿이면 받은 때와 가장 가까운 것을 준다', () => {
      put('3882-01012345678_20261113133500_mix.wav');
      put(FILE);
      put('3882-01012345678_20261113134100_mix.wav');

      expect(recordings.locate(CALL)).toBe(FILE);
    });

    it('자정을 넘긴 통화는 끝난 날의 폴더도 본다', () => {
      const lateFile = '3882-01012345678_20261114000002_mix.wav';
      put(lateFile, ['2026', '202611', '20261114']);
      const answeredAt = Date.parse('2026-11-13T23:59:58+09:00');

      expect(recordings.locate({ ...CALL, answeredAt, endedAt: answeredAt + 60_000 })).toBe(
        lateFile,
      );
    });
  });

  describe('읽기', () => {
    it('파일의 내용을 준다', () => {
      put(FILE, undefined, 'RIFF-소리');

      expect(recordings.read(FILE)?.toString('utf8')).toBe('RIFF-소리');
    });

    it('이 PC 에 없는 파일은 null 이다', () => {
      expect(recordings.read(FILE)).toBeNull();
    });
  });
});

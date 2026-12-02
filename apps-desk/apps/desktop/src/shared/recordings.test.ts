import { describe, expect, it } from 'vitest';

import {
  isRecordingFileName,
  isRecordingQuery,
  matchesRecording,
  parseRecordingName,
  RECORDING_TIME_SLACK_MS,
  recordingDayFolder,
} from './recordings';

import type { RecordingName, RecordingQuery } from './recordings';

// 2026-11-13 13:37:31(한국 시간)에 내선 3882 가 010-1234-5678 과 한 통화의 녹음.
const FILE = '3882-01012345678_20261113133731_mix.wav';
const STARTED = Date.parse('2026-11-13T13:37:31+09:00');

function parsed(fileName: string): RecordingName {
  const name = parseRecordingName(fileName);
  if (name === null) {
    throw new Error(`${fileName} 을 읽지 못했다`);
  }
  return name;
}

// 13:37:30 에 받아 13:40:42 에 끊은 통화.
function query(changes: Partial<RecordingQuery> = {}): RecordingQuery {
  return {
    exten: '3882',
    callerNumber: '01012345678',
    answeredAt: STARTED - 1000,
    endedAt: STARTED + 191_000,
    ...changes,
  };
}

describe('녹음 파일의 이름', () => {
  it('센트릭스가 붙인 이름에서 내선 · 상대 번호 · 녹음을 시작한 때를 읽는다. 때는 한국 시간이다', () => {
    expect(parseRecordingName(FILE)).toStrictEqual({
      exten: '3882',
      callerNumber: '01012345678',
      startedAt: new Date(STARTED),
    });
    expect(parsed('3882-01012345678_20261113133731_mix.MP3').exten).toBe('3882');
  });

  it('번호를 숨긴 전화처럼 상대 번호가 비어 있어도 읽는다', () => {
    expect(parsed('3882-_20261113133731_mix.wav').callerNumber).toBe('');
  });

  it('센트릭스가 붙인 이름이 아니면 읽지 않는다', () => {
    for (const fileName of [
      '통화.wav',
      '3882-01012345678_20261113133731.wav',
      '3882-01012345678_2026111313373_mix.wav',
      '3882-01012345678_20261113133731_mix.txt',
      '388201012345678_20261113133731_mix.wav',
      '',
    ]) {
      expect(parseRecordingName(fileName)).toBeNull();
    }
  });

  it('파일 이름만 받는다. 경로가 섞였거나 점만으로 된 이름은 받지 않는다', () => {
    expect(isRecordingFileName(FILE)).toBe(true);
    expect(isRecordingFileName('통화 녹음.wav')).toBe(true);
    for (const value of [
      `..\\${FILE}`,
      `../${FILE}`,
      `C:${FILE}`,
      '..',
      '.',
      '',
      'a\nb.wav',
      'x'.repeat(256),
      null,
      42,
    ]) {
      expect(isRecordingFileName(value)).toBe(false);
    }
  });

  it('날마다의 폴더는 연 / 연월 / 연월일이다. 한국 시간의 날짜로 가른다', () => {
    expect(recordingDayFolder(new Date(STARTED))).toStrictEqual(['2026', '202611', '20261113']);
    // 협정 세계시로는 아직 12일이지만 한국은 13일 새벽이다.
    expect(recordingDayFolder(new Date('2026-11-12T15:30:00Z'))).toStrictEqual([
      '2026',
      '202611',
      '20261113',
    ]);
    expect(recordingDayFolder(new Date('2026-12-31T15:00:00Z'))).toStrictEqual([
      '2027',
      '202701',
      '20270101',
    ]);
  });
});

describe('통화와 녹음 파일 맞추기', () => {
  it('내선과 상대 번호가 같고, 녹음을 시작한 때가 통화하던 때면 그 통화의 녹음이다', () => {
    expect(matchesRecording(parsed(FILE), query())).toBe(true);
  });

  it('내선이나 상대 번호가 다르면 아니다', () => {
    expect(matchesRecording(parsed(FILE), query({ exten: '3877' }))).toBe(false);
    expect(matchesRecording(parsed(FILE), query({ callerNumber: '01099990000' }))).toBe(false);
  });

  it('상대 번호는 숫자만 견준다', () => {
    expect(matchesRecording(parsed(FILE), query({ callerNumber: '010-1234-5678' }))).toBe(true);
  });

  it('내선이나 상대 번호를 모르면 그것은 견주지 않는다', () => {
    expect(matchesRecording(parsed(FILE), query({ exten: null, callerNumber: null }))).toBe(true);
  });

  it('PC 의 시계가 어긋나 있을 수 있어 앞뒤로 5분은 봐준다. 그 밖이면 다른 통화다', () => {
    const name = parsed(FILE);
    const early = query({
      answeredAt: STARTED + RECORDING_TIME_SLACK_MS,
      endedAt: STARTED + RECORDING_TIME_SLACK_MS + 60_000,
    });
    const late = query({
      answeredAt: STARTED - 600_000,
      endedAt: STARTED - RECORDING_TIME_SLACK_MS,
    });

    expect(matchesRecording(name, early)).toBe(true);
    expect(matchesRecording(name, late)).toBe(true);
    expect(matchesRecording(name, { ...early, answeredAt: early.answeredAt + 1 })).toBe(false);
    expect(matchesRecording(name, { ...late, endedAt: late.endedAt - 1 })).toBe(false);
  });

  it('찾을 때 견주는 것의 모양을 본다', () => {
    expect(isRecordingQuery(query())).toBe(true);
    expect(isRecordingQuery(query({ exten: null, callerNumber: null }))).toBe(true);
    for (const value of [
      null,
      'x',
      { ...query(), answeredAt: '1' },
      { ...query(), endedAt: Number.NaN },
      { ...query(), exten: 3882 },
      { ...query(), callerNumber: 'x'.repeat(33) },
      { exten: null, callerNumber: null },
    ]) {
      expect(isRecordingQuery(value)).toBe(false);
    }
  });
});

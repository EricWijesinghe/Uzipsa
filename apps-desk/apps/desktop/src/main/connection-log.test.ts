import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import {
  createConnectionLog,
  describeFailedRequest,
  LOG_FILE_NAME,
  OLD_LOG_FILE_NAME,
} from './connection-log';

// 이 PC 의 시각으로 만든다. 기록도 이 PC 의 시각으로 적으므로 어느 시간대에서 돌려도 같은 글자가 나온다.
const MORNING = new Date(2026, 10, 17, 9, 5, 7, 42);

describe('연결 기록 파일', () => {
  let directory = '';
  let folder = '';

  beforeEach(() => {
    directory = mkdtempSync(join(tmpdir(), 'desk-log-'));
    folder = join(directory, 'logs');
  });

  afterEach(() => {
    rmSync(directory, { recursive: true, force: true });
  });

  function read(name = LOG_FILE_NAME): string {
    return readFileSync(join(folder, name), 'utf8');
  }

  it('폴더가 없으면 만들고, 한 줄에 시각 · 어느 쪽 일인지 · 글을 적는다', () => {
    const log = createConnectionLog({ folder, now: () => MORNING });

    log.write('server', '실시간 연결 붙음');
    log.write('keyphone', '로그인 실패 status=-2');
    log.write('update', '새 버전을 받지 못함');

    expect(read()).toBe(
      [
        '2026-11-17 09:05:07.042 [서버] 실시간 연결 붙음',
        '2026-11-17 09:05:07.042 [키폰] 로그인 실패 status=-2',
        '2026-11-17 09:05:07.042 [업데이트] 새 버전을 받지 못함',
        '',
      ].join('\n'),
    );
  });

  it('전화번호는 가리고, 줄바꿈이 들어 있어도 한 줄로 적는다', () => {
    const log = createConnectionLog({ folder, now: () => MORNING });

    log.write('keyphone', '명령 오류 data=01012345678\n둘째 줄');

    expect(read()).toBe('2026-11-17 09:05:07.042 [키폰] 명령 오류 data=010****5678 둘째 줄\n');
  });

  it('정해 둔 크기를 넘으면 지난 것으로 돌리고 새로 쓴다. 지난 것은 하나만 둔다', () => {
    // 한 줄이 41바이트다. 석 줄을 적으면 정해 둔 크기를 넘는다.
    const log = createConnectionLog({ folder, now: () => MORNING, maxBytes: 120 });

    for (const text of ['첫째', '둘째', '셋째', '넷째', '다섯째', '여섯째', '일곱째']) {
      log.write('server', text);
    }

    expect(read(OLD_LOG_FILE_NAME)).toBe(
      [
        '2026-11-17 09:05:07.042 [서버] 넷째',
        '2026-11-17 09:05:07.042 [서버] 다섯째',
        '2026-11-17 09:05:07.042 [서버] 여섯째',
        '',
      ].join('\n'),
    );
    expect(read()).toBe('2026-11-17 09:05:07.042 [서버] 일곱째\n');
  });

  it('쓰는 사이에 폴더가 지워져도 다시 만들어 적는다', () => {
    const log = createConnectionLog({ folder, now: () => MORNING });
    log.write('server', '첫째');
    rmSync(folder, { recursive: true, force: true });

    log.write('server', '둘째');

    expect(read()).toBe('2026-11-17 09:05:07.042 [서버] 둘째\n');
  });

  it('적을 수 없는 자리여도 멈추지 않는다', () => {
    // 폴더가 있어야 할 자리에 파일이 있다.
    writeFileSync(folder, '');
    const log = createConnectionLog({ folder, now: () => MORNING });

    expect(() => {
      log.write('server', '실시간 연결 붙음');
    }).not.toThrow();
    expect(log.ensureFolder()).toBe(folder);
  });

  it('폴더를 열라고 하면 없을 때 만들어서 그 자리를 돌려준다', () => {
    const log = createConnectionLog({ folder });

    expect(existsSync(folder)).toBe(false);
    expect(log.ensureFolder()).toBe(folder);
    expect(existsSync(folder)).toBe(true);
  });
});

describe('서버에 닿지 못한 요청', () => {
  it('무슨 요청이 왜 닿지 못했는지 남긴다. 주소의 물음표 뒤는 버린다', () => {
    expect(
      describeFailedRequest({
        method: 'GET',
        url: 'https://api.example.test/v1/desk/calls/by-caller?q=01012345678',
        error: 'net::ERR_NAME_NOT_RESOLVED',
      }),
    ).toBe(
      '요청이 닿지 못함 GET https://api.example.test/v1/desk/calls/by-caller net::ERR_NAME_NOT_RESOLVED',
    );
    expect(
      describeFailedRequest({
        method: 'GET',
        url: 'wss://api.example.test/ws',
        error: 'net::ERR_CONNECTION_RESET',
      }),
    ).toBe('요청이 닿지 못함 GET wss://api.example.test/ws net::ERR_CONNECTION_RESET');
  });

  it('그만둔 요청과 앱 안의 파일을 읽는 요청은 남기지 않는다', () => {
    expect(
      describeFailedRequest({
        method: 'GET',
        url: 'https://api.example.test/v1/desk/calls',
        error: 'net::ERR_ABORTED',
      }),
    ).toBeNull();
    expect(
      describeFailedRequest({
        method: 'GET',
        url: 'app://desk/assets/missing.js',
        error: 'net::ERR_FILE_NOT_FOUND',
      }),
    ).toBeNull();
  });
});

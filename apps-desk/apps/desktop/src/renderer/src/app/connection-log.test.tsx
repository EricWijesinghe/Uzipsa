import { ApiError } from '@desk/api';
import { failure } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { ATTEMPT_TIMEOUT_MS } from '../keyphone/keyphone-store';
import { LOGIN_INFO, signedIn, turns } from '../keyphone/test-keyphone';
import { createTestApp } from '../test-app';
import { desktop, tellKeyphone } from '../test-setup';

import { describeError, describeRealtimeFailure } from './connection-log';

const REFRESH = '/v1/auth/refresh';

async function pass(ms = 0): Promise<void> {
  await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
}

// 연결 기록에 남긴 줄. area 가 그곳인 것만.
function written(area: 'server' | 'keyphone'): string[] {
  return desktop.writeLog.mock.calls
    .map(([entry]) => entry)
    .filter((entry) => entry.area === area)
    .map((entry) => entry.text);
}

describe('연결 기록에 남길 말', () => {
  it('서버 오류는 어떤 실패인지 · 상태 · 오류 코드만 남긴다. 서버가 준 문구는 넣지 않는다', () => {
    expect(
      describeError(
        new ApiError({
          kind: 'server',
          message: '요청 실패',
          status: 403,
          code: 'PHONE_NOT_ASSIGNED',
          serverMessage: '배정되지 않은 키폰입니다',
        }),
      ),
    ).toBe('server 403 PHONE_NOT_ASSIGNED');
    expect(describeError(new ApiError({ kind: 'http', message: '요청 실패', status: 502 }))).toBe(
      'http 502',
    );
    expect(describeError(new ApiError({ kind: 'network', message: '요청 실패' }))).toBe('network');
    expect(describeError(new TypeError('Failed to fetch'))).toBe('TypeError');
    expect(describeError('문자열')).toBe('unknown');
  });

  it('실시간 연결이 붙지 못한 까닭을 한 줄로 적는다', () => {
    expect(describeRealtimeFailure({ kind: 'closed', code: 1006, opened: false })).toBe(
      '실시간 연결이 닫힘 code=1006 붙기 전에',
    );
    expect(describeRealtimeFailure({ kind: 'closed', code: null, opened: true })).toBe(
      '실시간 연결이 닫힘 code=null 붙어 있다가',
    );
    expect(describeRealtimeFailure({ kind: 'refused', message: '토큰이 올바르지 않다' })).toBe(
      '실시간 연결을 서버가 받아 주지 않음 토큰이 올바르지 않다',
    );
    expect(describeRealtimeFailure({ kind: 'refused', message: null })).toBe(
      '실시간 연결을 서버가 받아 주지 않음',
    );
    expect(describeRealtimeFailure({ kind: 'socket' })).toBe('실시간 연결을 만들지 못함');
    expect(
      describeRealtimeFailure({
        kind: 'token',
        error: new ApiError({ kind: 'timeout', message: '요청 실패' }),
      }),
    ).toBe('실시간 연결에 쓸 토큰을 받지 못함 timeout');
  });
});

describe('앱이 연결 기록에 남기는 것', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('실시간 연결이 붙고 끊기는 것과 끊긴 까닭을 남긴다', async () => {
    const app = await signedIn(async (ms) => vi.advanceTimersByTimeAsync(ms));

    expect(written('server')).toStrictEqual(['실시간 연결 붙는 중', '실시간 연결 붙음']);

    app.stomp.mode('down');
    app.stomp.drop();
    await pass(1000);

    expect(written('server').slice(2)).toStrictEqual([
      '실시간 연결이 닫힘 code=1006 붙어 있다가',
      '실시간 연결 끊겨서 다시 붙는 중',
      '실시간 연결이 닫힘 code=1006 붙기 전에',
    ]);
  });

  it('켤 때 서버에 닿지 못하면 까닭을 남긴다', async () => {
    const app = createTestApp();
    app.server.on('POST', REFRESH, () => failure(503, 'INTERNAL_SERVER_ERROR'));

    await app.auth.start();
    await pass();

    expect(written('server')).toStrictEqual(['서버에 닿지 못함 server 503 INTERNAL_SERVER_ERROR']);
  });

  it('키폰 로그인 정보를 받지 못하면 까닭을 남긴다', async () => {
    const app = createTestApp();
    app.server.on('GET', LOGIN_INFO, () => failure(403, 'PHONE_NOT_ASSIGNED'));

    await app.auth.start();
    await pass();

    expect(written('keyphone')).toStrictEqual([
      '키폰 로그인 정보를 받지 못함 server 403 PHONE_NOT_ASSIGNED',
    ]);
  });

  it('시한 안에 키폰에 붙지 못하면 그렇다고 남긴다', async () => {
    // 보조 프로그램이 떠도 로그인 결과를 알리지 않는다.
    desktop.sendKeyphone.mockImplementation(() => undefined);
    await signedIn(async (ms) => vi.advanceTimersByTimeAsync(ms));

    expect(written('keyphone')).toStrictEqual([]);

    await pass(ATTEMPT_TIMEOUT_MS);

    expect(written('keyphone')).toStrictEqual(['시한 안에 붙지 못함']);
  });

  it('키폰 연결이 붙자마자 끊기기를 되풀이해 멈추면 그렇다고 남긴다', async () => {
    await signedIn(async (ms) => vi.advanceTimersByTimeAsync(ms));

    tellKeyphone({ type: 'disconnected' });
    await pass(2000);
    tellKeyphone({ type: 'disconnected' });
    await pass(2000);
    expect(written('keyphone')).toStrictEqual([]);

    tellKeyphone({ type: 'disconnected' });
    await pass();

    expect(written('keyphone')).toStrictEqual(['붙자마자 끊기기를 되풀이해 다시 붙지 않음']);
  });
});

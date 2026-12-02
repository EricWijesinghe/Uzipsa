import { failure, json, serverResponses } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createTestApp } from '../test-app';
import { desktop, tellKeyphone } from '../test-setup';

import { HEARTBEAT_MS } from './keyphone-store';
import { ANSWERED, ENDED, LOGIN_INFO, PROGRAM, requestsTo, signedIn, turns } from './test-keyphone';

import type { TestApp } from '../test-app';

const ME = '/v1/desk/me';

async function pass(ms = 0): Promise<void> {
  await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
}

async function running(): Promise<TestApp> {
  return signedIn(async (time) => vi.advanceTimersByTimeAsync(time));
}

function link(app: TestApp): string {
  return app.keyphone.getState().link;
}

describe('키폰 연결', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('붙기', () => {
    it('로그인하면 보조 프로그램을 띄우고, 서버에서 받은 로그인 정보 그대로 키폰에 로그인한다', async () => {
      const app = await running();

      expect(desktop.startKeyphone).toHaveBeenCalledOnce();
      expect(requestsTo(app, 'GET', LOGIN_INFO)).toHaveLength(1);
      expect(desktop.sendKeyphone).toHaveBeenCalledExactlyOnceWith({
        type: 'login',
        id: '07012340002',
        password: 'centrex-pass1',
      });
      expect(link(app)).toBe('on');
    });

    it('보조 프로그램이 뜨기 전에는 로그인 정보를 받지 않는다. 뜨는 동안은 "연결하는 중"이다', async () => {
      desktop.startKeyphone.mockImplementation(() => undefined);
      const app = await running();

      expect(link(app)).toBe('connecting');
      expect(requestsTo(app, 'GET', LOGIN_INFO)).toHaveLength(0);
      expect(desktop.sendKeyphone).not.toHaveBeenCalled();

      tellKeyphone({ type: 'ready', available: true });
      await pass();

      expect(link(app)).toBe('on');
    });

    it('배정된 키폰이 없으면 보조 프로그램을 띄우지 않는다', async () => {
      const app = createTestApp();
      app.server.on('GET', ME, () =>
        json(200, { success: true, data: { ...serverResponses.me.data, phones: [] } }),
      );
      await app.auth.start();
      await pass();

      expect(link(app)).toBe('none');
      expect(desktop.startKeyphone).not.toHaveBeenCalled();
    });

    it('로그인하지 않았으면 띄우지 않는다', async () => {
      const app = createTestApp({ refreshToken: null });
      await app.auth.start();
      await pass();

      expect(link(app)).toBe('none');
      expect(desktop.startKeyphone).not.toHaveBeenCalled();
    });

    it('로그아웃하면 보조 프로그램을 끈다. 다시 로그인하면 새로 띄운다', async () => {
      const app = await running();

      await app.auth.logout();
      await pass();

      expect(desktop.stopKeyphone).toHaveBeenCalledOnce();
      expect(link(app)).toBe('none');

      await app.auth.login({ loginId: 'agent02', password: 'password1' });
      await pass();

      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
      expect(link(app)).toBe('on');
    });
  });

  describe('서버에 알리기', () => {
    it('붙으면 바로 알리고, 붙어 있는 동안 1분마다 다시 알린다', async () => {
      const app = await running();
      expect(requestsTo(app, 'PUT', PROGRAM)).toHaveLength(1);

      await pass(HEARTBEAT_MS);
      await pass(HEARTBEAT_MS);

      expect(requestsTo(app, 'PUT', PROGRAM)).toHaveLength(3);
    });

    it('한 번 못 알려도 다음 차례에 다시 알린다', async () => {
      const app = createTestApp();
      app.server.on('PUT', PROGRAM, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await app.auth.start();
      await pass();

      await pass(HEARTBEAT_MS);

      expect(link(app)).toBe('on');
      expect(requestsTo(app, 'PUT', PROGRAM)).toHaveLength(2);
    });

    it('내 키폰이 전화를 받으면 그 순간 상대 번호와 함께 알린다', async () => {
      const app = await running();
      app.server.on('POST', ANSWERED, () => json(200, serverResponses.phoneSignal));

      tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
      await pass();

      expect(requestsTo(app, 'POST', ANSWERED).map((request) => request.body)).toStrictEqual([
        { phoneId: 11, callerNumber: '01012345678' },
      ]);
    });

    it('상대 번호를 모르면 번호 없이 알린다', async () => {
      const app = await running();
      app.server.on('POST', ANSWERED, () => json(200, serverResponses.phoneSignal));

      tellKeyphone({ type: 'answered', callerNumber: null });
      await pass();

      expect(requestsTo(app, 'POST', ANSWERED).map((request) => request.body)).toStrictEqual([
        { phoneId: 11 },
      ]);
    });

    it('받은 통화가 끝나면 알린다. 받지 않은 채 끝난 전화는 알리지 않는다', async () => {
      const app = await running();
      app.server.on('POST', ENDED, () => json(200, serverResponses.phoneSignal));

      tellKeyphone({ type: 'ended', answered: false });
      await pass();
      expect(requestsTo(app, 'POST', ENDED)).toHaveLength(0);

      tellKeyphone({ type: 'ended', answered: true });
      await pass();

      expect(requestsTo(app, 'POST', ENDED).map((request) => request.body)).toStrictEqual([
        { phoneId: 11 },
      ]);
    });

    it('못 알리면 2초 뒤에 다시 해 본다. 세 번까지만', async () => {
      const app = await running();
      app.server.on('POST', ANSWERED, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
      await pass();
      expect(requestsTo(app, 'POST', ANSWERED)).toHaveLength(1);

      await pass(2000);
      await pass(2000);
      await pass(2000);

      expect(requestsTo(app, 'POST', ANSWERED)).toHaveLength(3);
    });

    it('받음을 다시 보내는 동안 끝이 와도 받음 다음에 끝을 알린다', async () => {
      const app = await running();
      let failing = true;
      app.server.on('POST', ANSWERED, () =>
        failing ? failure(503, 'INTERNAL_SERVER_ERROR') : json(200, serverResponses.phoneSignal),
      );
      app.server.on('POST', ENDED, () => json(200, serverResponses.phoneSignal));

      tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
      await pass();
      tellKeyphone({ type: 'ended', answered: true });
      await pass();
      expect(requestsTo(app, 'POST', ENDED)).toHaveLength(0);

      failing = false;
      await pass(2000);

      const signals = app.server.requests
        .filter((request) => request.path === ANSWERED || request.path === ENDED)
        .map((request) => request.path);
      expect(signals).toStrictEqual([ANSWERED, ANSWERED, ENDED]);
    });

    it('아직 붙지 않았을 때 온 받음 · 끝은 알리지 않는다', async () => {
      desktop.sendKeyphone.mockImplementation(() => undefined);
      const app = await running();
      expect(link(app)).toBe('connecting');

      tellKeyphone({ type: 'answered', callerNumber: '01012345678' });
      tellKeyphone({ type: 'ended', answered: true });
      await pass();

      expect(requestsTo(app, 'POST', ANSWERED)).toHaveLength(0);
      expect(requestsTo(app, 'POST', ENDED)).toHaveLength(0);
    });
  });
});

import { failure, json, serverResponses } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { PROFILE_REFRESH_MS } from '../app/auth-store';
import { createTestApp } from '../test-app';
import { desktop, tellKeyphone } from '../test-setup';

import { ATTEMPT_TIMEOUT_MS, GIVE_UP_MS, HEARTBEAT_MS } from './keyphone-store';
import { LOGIN_INFO, PROGRAM, requestsTo, signedIn, turns } from './test-keyphone';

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

// 보조 프로그램이 뜨기는 하는데 키폰에 붙지 못하는 PC.
function failLogins(): void {
  desktop.sendKeyphone.mockImplementation(() => {
    tellKeyphone({ type: 'login', ok: false, reason: 'failed' });
  });
}

function succeedLogins(): void {
  desktop.sendKeyphone.mockImplementation(() => {
    tellKeyphone({ type: 'login', ok: true, exten: '3882' });
  });
}

describe('키폰 연결이 끊겼을 때', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('스스로 다시 붙기', () => {
    it('끊기면 "연결하는 중"으로 바뀌고 서버에 떨어졌다고 알린다. 2초 뒤 보조 프로그램을 새로 띄워 다시 붙는다', async () => {
      const app = await running();

      tellKeyphone({ type: 'disconnected' });
      await pass();

      expect(link(app)).toBe('connecting');
      expect(requestsTo(app, 'DELETE', PROGRAM)).toHaveLength(1);
      expect(desktop.startKeyphone).toHaveBeenCalledOnce();

      await pass(2000);

      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
      expect(requestsTo(app, 'GET', LOGIN_INFO)).toHaveLength(2);
      expect(link(app)).toBe('on');
    });

    it('보조 프로그램이 꺼져도 같다', async () => {
      const app = await running();

      tellKeyphone({ type: 'exited' });
      await pass(2000);

      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
      expect(link(app)).toBe('on');
    });

    it('끊겨 있는 동안에는 1분마다의 알림을 보내지 않는다. 다시 붙으면 다시 보낸다', async () => {
      failLogins();
      const app = await running();

      await pass(180_000);
      expect(requestsTo(app, 'PUT', PROGRAM)).toHaveLength(0);

      succeedLogins();
      await pass(60_000);

      expect(link(app)).toBe('on');
      expect(requestsTo(app, 'PUT', PROGRAM)).toHaveLength(1);
    });

    it('못 붙을수록 천천히 다시 해 본다: 2초 · 5초 · 10초 · 30초, 그 뒤로는 1분마다', async () => {
      failLogins();
      await running();
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(1);

      await pass(2000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
      await pass(5000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(3);
      await pass(10_000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(4);
      await pass(30_000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(5);
      await pass(59_000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(5);
      await pass(1000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(6);
      await pass(60_000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(7);
    });

    it('30초 넘게 못 붙으면 "끊김"이 된다. 그 뒤에도 뒤에서 계속 붙어 보고, 붙으면 돌아온다', async () => {
      failLogins();
      const app = await running();

      await pass(GIVE_UP_MS - 1);
      expect(link(app)).toBe('connecting');
      await pass(1);
      expect(link(app)).toBe('off');

      succeedLogins();
      await pass(60_000);

      expect(link(app)).toBe('on');
    });

    it('보조 프로그램이 떠서 로그인까지 15초 안에 못 끝내면 새로 띄운다', async () => {
      desktop.startKeyphone.mockImplementation(() => undefined);
      await running();

      await pass(ATTEMPT_TIMEOUT_MS);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(1);
      await pass(2000);

      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
    });

    it('시한을 넘긴 시도의 보조 프로그램은 끈다. 늦게 온 로그인 성공을 붙은 것으로 치지 않는다', async () => {
      desktop.sendKeyphone.mockImplementation(() => undefined);
      const app = await running();

      await pass(ATTEMPT_TIMEOUT_MS);

      expect(desktop.stopKeyphone).toHaveBeenCalledOnce();

      tellKeyphone({ type: 'login', ok: true, exten: '3882' });
      await pass();

      expect(link(app)).toBe('connecting');
      expect(requestsTo(app, 'PUT', PROGRAM)).toHaveLength(0);
    });

    it('늦게 붙은 뒤에도 남은 타이머가 그 연결을 다시 끊지 않는다', async () => {
      desktop.sendKeyphone.mockImplementation(() => undefined);
      const app = await running();
      await pass(ATTEMPT_TIMEOUT_MS);
      succeedLogins();
      await pass(2000);
      expect(link(app)).toBe('on');
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);

      await pass(ATTEMPT_TIMEOUT_MS + 60_000);

      expect(link(app)).toBe('on');
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
      expect(requestsTo(app, 'DELETE', PROGRAM)).toHaveLength(0);
    });

    it('한 번의 시도에 로그인 실패 · 끊김 · 꺼짐이 잇달아 와도 한 번만 실패로 친다', async () => {
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: false, reason: 'failed' });
        tellKeyphone({ type: 'disconnected' });
        tellKeyphone({ type: 'exited' });
      });
      await running();

      // 세 번으로 셌다면 다음 시도는 2초가 아니라 10초 뒤다.
      await pass(2000);

      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
    });

    it('서버에서 로그인 정보를 못 받아도 다시 해 본다', async () => {
      const app = createTestApp();
      app.server.on('GET', LOGIN_INFO, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await app.auth.start();
      await pass();
      expect(link(app)).toBe('connecting');
      expect(desktop.sendKeyphone).not.toHaveBeenCalled();

      app.server.on('GET', LOGIN_INFO, () => json(200, serverResponses.phoneLogin));
      await pass(2000);

      expect(link(app)).toBe('on');
    });

    it('붙는 중에 보조 프로그램 안에서 문제가 나면 다시 해 본다. 붙어 있는 동안의 문제는 끊긴 것으로 보지 않는다', async () => {
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'error' });
      });
      const app = await running();
      succeedLogins();
      await pass(2000);
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
      expect(link(app)).toBe('on');

      tellKeyphone({ type: 'error' });
      await pass(60_000);

      expect(link(app)).toBe('on');
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
    });
  });

  describe('배정이 바뀌었을 때', () => {
    function profile(phones: unknown[]): Response {
      return json(200, { success: true, data: { ...serverResponses.me.data, phones } });
    }

    it('서버가 내 키폰이 아니라고 하면 내 정보를 다시 받는다. 배정이 풀렸으면 더 붙어 보지 않는다', async () => {
      const app = createTestApp();
      app.server.on('GET', LOGIN_INFO, () => failure(403, 'PHONE_NOT_MINE'));
      await app.auth.start();
      app.server.on('GET', ME, () => profile([]));
      await pass();

      expect(link(app)).toBe('none');

      await pass(60_000);

      expect(desktop.startKeyphone).toHaveBeenCalledOnce();
      expect(requestsTo(app, 'GET', LOGIN_INFO)).toHaveLength(1);
    });

    it('붙어 있는 동안 배정이 풀리면 다음 알림에서 알아채고 보조 프로그램을 끈다', async () => {
      const app = await running();
      app.server.on('PUT', PROGRAM, () => failure(403, 'PHONE_NOT_MINE'));
      app.server.on('GET', ME, () => profile([]));

      await pass(HEARTBEAT_MS);

      expect(link(app)).toBe('none');
      expect(desktop.stopKeyphone).toHaveBeenCalledOnce();
    });

    it('로그인한 뒤에 키폰이 배정되면 1분 안에 알아채고 붙는다', async () => {
      const app = createTestApp();
      app.server.on('GET', ME, () => profile([]));
      await app.auth.start();
      await pass();
      expect(link(app)).toBe('none');

      app.server.on('GET', ME, () => json(200, serverResponses.me));
      await pass(PROFILE_REFRESH_MS);

      expect(desktop.startKeyphone).toHaveBeenCalledOnce();
      expect(link(app)).toBe('on');
    });

    it('다른 키폰으로 바뀌면 붙어 있던 것을 끄고 새 키폰에 붙는다', async () => {
      const app = await running();
      app.server.on('GET', '/v1/desk/phones/12/centrex-login', () =>
        json(200, serverResponses.phoneLogin),
      );
      app.server.on('GET', ME, () =>
        profile([{ id: 12, number070: '07012340003', exten: null, label: '자리 3' }]),
      );

      await pass(PROFILE_REFRESH_MS);

      expect(desktop.stopKeyphone).toHaveBeenCalledOnce();
      expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
      expect(requestsTo(app, 'GET', '/v1/desk/phones/12/centrex-login')).toHaveLength(1);
      expect(app.keyphone.getState().mySeat).toStrictEqual({
        label: '자리 3',
        number070: '07012340003',
      });
    });
  });

  describe('"다시 연결" 단추', () => {
    it('기다리지 않고 바로 붙어 본다. 다시 "연결하는 중"부터다', async () => {
      failLogins();
      const app = await running();
      await pass(GIVE_UP_MS);
      const started = desktop.startKeyphone.mock.calls.length;
      desktop.sendKeyphone.mockImplementation(() => undefined);

      app.keyphone.retry();
      await pass();

      expect(desktop.startKeyphone).toHaveBeenCalledTimes(started + 1);
      expect(link(app)).toBe('connecting');

      tellKeyphone({ type: 'login', ok: true, exten: '3882' });
      await pass();

      expect(link(app)).toBe('on');
    });

    it('붙어 있을 때는 아무 일도 하지 않는다', async () => {
      const app = await running();

      app.keyphone.retry();
      await pass();

      expect(desktop.startKeyphone).toHaveBeenCalledOnce();
      expect(link(app)).toBe('on');
    });
  });
});

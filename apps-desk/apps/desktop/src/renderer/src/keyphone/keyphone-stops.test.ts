import { json } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { desktop, tellKeyphone } from '../test-setup';

import { LOGIN_INFO, requestsTo, signedIn, turns } from './test-keyphone';

import type { TestApp } from '../test-app';

async function pass(ms = 0): Promise<void> {
  await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
}

async function running(): Promise<TestApp> {
  return signedIn(async (time) => vi.advanceTimersByTimeAsync(time));
}

function link(app: TestApp): string {
  return app.keyphone.getState().link;
}

function succeedLogins(): void {
  desktop.sendKeyphone.mockImplementation(() => {
    tellKeyphone({ type: 'login', ok: true, exten: '3882' });
  });
}

describe('키폰에 붙지 못하는데 다시 해 봐도 같은 경우', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it.each([
    ['notInstalled', 'missing'],
    ['failed', 'broken'],
  ] as const)(
    '키폰 연결 부품을 쓸 수 없으면(%s) 보조 프로그램을 끄고 다시 띄우지 않는다',
    async (reason, expected) => {
      desktop.startKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'ready', available: false, reason });
      });
      const app = await running();

      await pass(120_000);

      expect(link(app)).toBe(expected);
      expect(desktop.startKeyphone).toHaveBeenCalledOnce();
      expect(desktop.stopKeyphone).toHaveBeenCalledOnce();
      expect(requestsTo(app, 'GET', LOGIN_INFO)).toHaveLength(0);
    },
  );

  it('이 PC 에 보조 프로그램이 없어도 다시 띄우지 않는다', async () => {
    desktop.startKeyphone.mockImplementation(() => {
      tellKeyphone({ type: 'missing' });
    });
    const app = await running();

    await pass(120_000);

    expect(link(app)).toBe('absent');
    expect(desktop.startKeyphone).toHaveBeenCalledOnce();
  });

  it('Windows 가 보조 프로그램을 띄워 주지 않아도 다시 띄우지 않는다 — 띄울 때마다 보안 경고가 뜬다', async () => {
    desktop.startKeyphone.mockImplementation(() => {
      tellKeyphone({ type: 'blocked' });
    });
    const app = await running();

    await pass(120_000);

    expect(link(app)).toBe('blocked');
    expect(desktop.startKeyphone).toHaveBeenCalledOnce();
  });

  it('부품을 등록한 뒤 "다시 연결"을 누르면 프로그램을 껐다 켜지 않아도 붙는다', async () => {
    desktop.startKeyphone.mockImplementation(() => {
      tellKeyphone({ type: 'ready', available: false, reason: 'notInstalled' });
    });
    const app = await running();
    desktop.startKeyphone.mockImplementation(() => {
      tellKeyphone({ type: 'ready', available: true });
    });

    app.keyphone.retry();
    await pass();

    expect(link(app)).toBe('on');
  });

  it.each([
    ['wrongPassword', 'rejected'],
    ['notFound', 'unknown'],
  ] as const)(
    '센트릭스가 비밀번호나 번호를 받아 주지 않으면(%s) 스스로 다시 해 보지 않는다',
    async (reason, expected) => {
      desktop.sendKeyphone.mockImplementation(() => {
        tellKeyphone({ type: 'login', ok: false, reason });
      });
      const app = await running();

      await pass(120_000);

      expect(link(app)).toBe(expected);
      expect(desktop.startKeyphone).toHaveBeenCalledOnce();
      expect(desktop.stopKeyphone).toHaveBeenCalledOnce();
    },
  );

  it('"다시 연결"을 누르면 서버에서 로그인 정보를 새로 받아 다시 해 본다', async () => {
    desktop.sendKeyphone.mockImplementation(() => {
      tellKeyphone({ type: 'login', ok: false, reason: 'wrongPassword' });
    });
    const app = await running();
    expect(link(app)).toBe('rejected');
    // 관리자가 관리자 웹에서 비밀번호를 고쳤다.
    app.server.on('GET', LOGIN_INFO, () =>
      json(200, { success: true, data: { number070: '07012340002', password: 'centrex-pass2' } }),
    );
    succeedLogins();

    app.keyphone.retry();
    await pass();

    expect(desktop.sendKeyphone).toHaveBeenLastCalledWith({
      type: 'login',
      id: '07012340002',
      password: 'centrex-pass2',
    });
    expect(link(app)).toBe('on');
  });
});

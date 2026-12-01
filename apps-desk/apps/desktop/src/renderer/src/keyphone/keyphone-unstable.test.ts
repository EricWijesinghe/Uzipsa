import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { desktop, tellKeyphone } from '../test-setup';

import { STEADY_MS } from './keyphone-pace';
import { GIVE_UP_MS } from './keyphone-store';
import { PROGRAM, requestsTo, signedIn, turns } from './test-keyphone';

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

// 붙어 있다가 끊기고, 2초 뒤 스스로 다시 붙는다.
async function dropAndReconnect(): Promise<void> {
  tellKeyphone({ type: 'disconnected' });
  await pass(2000);
}

describe('키폰 연결이 붙자마자 끊기기를 되풀이할 때', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('연달아 세 번이면 다시 붙지 않는다. 보조 프로그램은 꺼 두고, 끊길 때마다 서버에 떨어졌다고 알렸다', async () => {
    const app = await running();

    await dropAndReconnect();
    await dropAndReconnect();
    expect(link(app)).toBe('on');
    expect(desktop.startKeyphone).toHaveBeenCalledTimes(3);

    tellKeyphone({ type: 'disconnected' });
    await pass();

    expect(link(app)).toBe('unstable');
    expect(requestsTo(app, 'DELETE', PROGRAM)).toHaveLength(3);
    expect(desktop.stopKeyphone).toHaveBeenCalledTimes(3);

    await pass(600_000);

    expect(link(app)).toBe('unstable');
    expect(desktop.startKeyphone).toHaveBeenCalledTimes(3);
  });

  it('보조 프로그램이 꺼지는 것으로 끊겨도 같이 센다', async () => {
    const app = await running();

    tellKeyphone({ type: 'exited' });
    await pass(2000);
    await dropAndReconnect();
    tellKeyphone({ type: 'exited' });
    await pass();

    expect(link(app)).toBe('unstable');
  });

  it('1분을 채우기 직전에 끊긴 것까지 센다', async () => {
    const app = await running();

    await pass(STEADY_MS - 1);
    await dropAndReconnect();
    await pass(STEADY_MS - 1);
    await dropAndReconnect();
    await pass(STEADY_MS - 1);
    tellKeyphone({ type: 'disconnected' });
    await pass();

    expect(link(app)).toBe('unstable');
  });

  it('1분 넘게 붙어 있던 연결이 끊기면 처음부터 다시 센다', async () => {
    const app = await running();
    await dropAndReconnect();
    await dropAndReconnect();

    await pass(STEADY_MS);
    await dropAndReconnect();
    expect(link(app)).toBe('on');

    // 다시 세 번을 채워야 멈춘다.
    await dropAndReconnect();
    await dropAndReconnect();
    expect(link(app)).toBe('on');

    tellKeyphone({ type: 'disconnected' });
    await pass();

    expect(link(app)).toBe('unstable');
  });

  it('사이에 붙지 못한 시도가 끼어도 이어서 센다', async () => {
    const app = await running();
    await dropAndReconnect();

    failLogins();
    tellKeyphone({ type: 'disconnected' });
    await pass(2000);
    await pass(5000);
    expect(link(app)).toBe('connecting');
    succeedLogins();
    await pass(10_000);
    expect(link(app)).toBe('on');

    tellKeyphone({ type: 'disconnected' });
    await pass();

    expect(link(app)).toBe('unstable');
  });

  it('붙지 못하기만 하는 것은 세지 않는다. "끊김"으로 보이고 뒤에서 계속 붙어 본다', async () => {
    failLogins();
    const app = await running();

    await pass(600_000);

    expect(link(app)).toBe('off');
    expect(desktop.startKeyphone.mock.calls.length).toBeGreaterThan(10);
  });

  it('"다시 연결"을 누르면 다시 붙고, 처음부터 다시 센다', async () => {
    const app = await running();
    await dropAndReconnect();
    await dropAndReconnect();
    tellKeyphone({ type: 'disconnected' });
    await pass();
    expect(link(app)).toBe('unstable');

    app.keyphone.retry();
    await pass();

    expect(link(app)).toBe('on');
    expect(desktop.startKeyphone).toHaveBeenCalledTimes(4);

    await dropAndReconnect();
    await dropAndReconnect();

    expect(link(app)).toBe('on');
  });

  it('멈춘 뒤에는 "끊김"으로 바뀌지 않는다', async () => {
    const app = await running();
    await dropAndReconnect();
    await dropAndReconnect();
    tellKeyphone({ type: 'disconnected' });

    await pass(GIVE_UP_MS);

    expect(link(app)).toBe('unstable');
  });
});

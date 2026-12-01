import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { desktop, tellKeyphone } from '../test-setup';

import { ATTEMPT_TIMEOUT_MS } from './keyphone-store';
import { LOGIN_INFO, requestsTo, signedIn, turns } from './test-keyphone';

import type { TestApp } from '../test-app';

const MINUTE = 60_000;

async function pass(ms = 0): Promise<void> {
  await turns(async (time) => vi.advanceTimersByTimeAsync(time), ms);
}

async function running(): Promise<TestApp> {
  return signedIn(async (time) => vi.advanceTimersByTimeAsync(time));
}

function link(app: TestApp): string {
  return app.keyphone.getState().link;
}

// 다른 프로그램(IQ200)이 그 번호로 먼저 로그인해 있다.
function refuseAsOccupied(): void {
  desktop.sendKeyphone.mockImplementation(() => {
    tellKeyphone({ type: 'login', ok: false, reason: 'inUse' });
  });
}

function succeedLogins(): void {
  desktop.sendKeyphone.mockImplementation(() => {
    tellKeyphone({ type: 'login', ok: true, exten: '3321' });
  });
}

describe('다른 프로그램이 내 키폰에 먼저 로그인해 있을 때', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    refuseAsOccupied();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('보조 프로그램을 끄고 1분 뒤에 다시 붙어 본다. 그동안에도 "다른 프로그램이 쓰는 중"으로 보인다', async () => {
    const app = await running();

    expect(link(app)).toBe('occupied');
    expect(desktop.startKeyphone).toHaveBeenCalledOnce();
    expect(desktop.stopKeyphone).toHaveBeenCalledOnce();

    await pass(MINUTE - 1);

    expect(desktop.startKeyphone).toHaveBeenCalledOnce();

    await pass(1);

    expect(desktop.startKeyphone).toHaveBeenCalledTimes(2);
    expect(requestsTo(app, 'GET', LOGIN_INFO)).toHaveLength(2);
    expect(link(app)).toBe('occupied');
  });

  it('30초가 지나도 "끊김"으로 바뀌지 않는다', async () => {
    const app = await running();

    await pass(45_000);

    expect(link(app)).toBe('occupied');
  });

  it('그 프로그램이 나가면 다음 차례에 스스로 붙는다', async () => {
    const app = await running();
    succeedLogins();

    await pass(MINUTE);

    expect(link(app)).toBe('on');
  });

  it('열 번까지는 1분마다, 그 뒤로는 5분마다 붙어 본다', async () => {
    await running();

    await pass(10 * MINUTE);

    expect(desktop.startKeyphone).toHaveBeenCalledTimes(11);

    await pass(4 * MINUTE);

    expect(desktop.startKeyphone).toHaveBeenCalledTimes(11);

    await pass(MINUTE);

    expect(desktop.startKeyphone).toHaveBeenCalledTimes(12);
  });

  it('"다시 연결"을 누르면 기다리지 않고 바로 붙어 본다. 간격도 처음부터 다시 센다', async () => {
    const app = await running();
    await pass(12 * MINUTE);
    const before = desktop.startKeyphone.mock.calls.length;

    app.keyphone.retry();
    await pass();

    expect(desktop.startKeyphone).toHaveBeenCalledTimes(before + 1);
    expect(link(app)).toBe('occupied');

    await pass(MINUTE);

    expect(desktop.startKeyphone).toHaveBeenCalledTimes(before + 2);
  });

  it('다시 붙어 보다 다른 까닭으로 못 붙으면 "연결하는 중"으로 바꾸고 여느 때처럼 다시 붙어 본다', async () => {
    const app = await running();
    // 이번에는 보조 프로그램이 뜨지 못한다.
    desktop.startKeyphone.mockImplementation(() => undefined);

    await pass(MINUTE + ATTEMPT_TIMEOUT_MS);

    expect(link(app)).toBe('connecting');

    await pass(2000);

    expect(desktop.startKeyphone).toHaveBeenCalledTimes(3);
  });

  it('붙어 있다가 끊긴 뒤 다시 붙으려는데 다른 프로그램이 차지했어도 같다', async () => {
    succeedLogins();
    const app = await running();
    expect(link(app)).toBe('on');
    refuseAsOccupied();

    tellKeyphone({ type: 'disconnected' });
    await pass(2000);

    expect(link(app)).toBe('occupied');
  });
});

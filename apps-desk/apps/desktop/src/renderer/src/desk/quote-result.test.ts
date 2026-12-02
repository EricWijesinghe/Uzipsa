import { failure, json, serverResponses } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { QUOTE_RETRY_MS } from './quote-store';
import { QUOTES, setUpDesk } from './test-desk';
import { asked, RING_101 } from './test-quote';

import type { DeskFixture } from './test-desk';
import type { Responder } from '@desk/api/testing';

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

// 김상담이 로그인해 있고 견적 칸이 화면에 떠 있는 앱.
async function running(): Promise<DeskFixture> {
  const fixture = setUpDesk();
  await fixture.auth.start();
  await settle();
  fixture.quotes.watch();
  await settle();
  return fixture;
}

async function ring(fixture: DeskFixture, ...messages: unknown[]): Promise<void> {
  for (const message of messages) {
    fixture.stomp.send(MY_CALLS, message);
  }
  await settle();
}

describe('견적 받아 오기', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('결과', () => {
    it('받아 오면 서버가 준 견적을 쥔다', async () => {
      const fixture = await running();

      await ring(fixture, RING_101);

      expect(fixture.quotes.getState().result).toMatchObject({
        kind: 'ready',
        quote: { pyeong: 32, quote: { total: 401_280 } },
      });
    });

    it('처음 받아 오는 동안은 받아 오는 중이다', async () => {
      const fixture = setUpDesk();
      await fixture.auth.start();
      await settle();

      fixture.quotes.watch();

      expect(fixture.quotes.getState().result).toStrictEqual({ kind: 'loading' });
    });

    it('조건을 바꿔 다시 받아 오는 동안에는 앞의 견적을 그대로 보인다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);

      fixture.quotes.setCondition('OCCUPIED');

      expect(fixture.quotes.getState().result.kind).toBe('ready');
    });

    it('받아 오는 사이에 조건을 또 바꾸면 늦게 온 앞의 답은 버린다', async () => {
      const fixture = await running();
      let release = (): void => undefined;
      const slow: Responder = async () => {
        await new Promise<void>((resolve) => {
          release = resolve;
        });
        return json(200, serverResponses.quoteUnavailable);
      };
      fixture.server.on('GET', QUOTES, slow);
      fixture.quotes.setCondition('OCCUPIED');
      await settle();
      fixture.server.on('GET', QUOTES, () => json(200, serverResponses.quote));

      const before = asked(fixture).length;

      fixture.quotes.setHousingType('VILLA');
      await settle();
      release();
      await settle();

      expect(fixture.quotes.getState().result).toMatchObject({
        kind: 'ready',
        quote: { quote: { total: 401_280 } },
      });
      // 버린 요청 때문에 같은 조건을 한 번 더 묻지 않는다.
      expect(asked(fixture)).toHaveLength(before + 1);
    });

    it('받아 오지 못하면 알리고 5초마다 스스로 다시 받아 온다', async () => {
      const fixture = await running();
      fixture.server.on('GET', QUOTES, () => failure(503, 'INTERNAL_SERVER_ERROR'));

      fixture.quotes.setCondition('OCCUPIED');
      await settle();

      expect(fixture.quotes.getState().result).toStrictEqual({ kind: 'failed' });

      const before = asked(fixture).length;
      await vi.advanceTimersByTimeAsync(QUOTE_RETRY_MS);

      expect(asked(fixture)).toHaveLength(before + 1);
      expect(fixture.quotes.getState().result).toStrictEqual({ kind: 'failed' });

      fixture.server.on('GET', QUOTES, () => json(200, serverResponses.quote));
      await vi.advanceTimersByTimeAsync(QUOTE_RETRY_MS);

      expect(fixture.quotes.getState().result.kind).toBe('ready');
    });

    it('받아 오지 못한 뒤 조건을 바꾸면 기다리지 않고 바로 다시 받는다', async () => {
      const fixture = await running();
      fixture.server.on('GET', QUOTES, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      fixture.quotes.setCondition('OCCUPIED');
      await settle();
      fixture.server.on('GET', QUOTES, () => json(200, serverResponses.quote));

      fixture.quotes.setHousingType('VILLA');
      await settle();

      expect(fixture.quotes.getState().result.kind).toBe('ready');
    });
  });

  describe('견적 칸이 화면에 없을 때', () => {
    it('받아 오지 않는다. 화면에 뜨면 그때 받아 온다', async () => {
      const fixture = setUpDesk();
      await fixture.auth.start();
      await settle();
      fixture.quotes.setCondition('OCCUPIED');
      await vi.advanceTimersByTimeAsync(1000);

      expect(asked(fixture)).toStrictEqual([]);

      fixture.quotes.watch();
      await settle();

      expect(asked(fixture)).toHaveLength(1);
    });

    it('화면에서 사라지면 다시 받아 오기도 멈춘다', async () => {
      const fixture = setUpDesk();
      fixture.server.on('GET', QUOTES, () => failure(503, 'INTERNAL_SERVER_ERROR'));
      await fixture.auth.start();
      await settle();
      const unwatch = fixture.quotes.watch();
      await settle();
      const before = asked(fixture).length;

      unwatch();
      await vi.advanceTimersByTimeAsync(10 * QUOTE_RETRY_MS);

      expect(asked(fixture)).toHaveLength(before);
    });
  });

  it('로그아웃하면 조건을 모두 비운다 — 다음 사람이 앞사람의 견적 조건을 이어 받지 않는다', async () => {
    const fixture = await running();
    fixture.server.on('POST', '/v1/auth/staff/login', () => json(200, serverResponses.login));
    fixture.quotes.setPyeong(59);
    fixture.quotes.setRegion('mokpo');

    await fixture.auth.logout();

    expect(fixture.quotes.getState()).toMatchObject({
      combo: { regionId: null, brandId: null },
      result: { kind: 'empty' },
    });

    await fixture.auth.login({ loginId: 'agent02', password: 'password1' });
    await settle();

    expect(fixture.quotes.getState()).toMatchObject({ combo: { regionId: 'gwangju' }, pyeong: 32 });
  });

  it('바뀐 것이 없으면 듣는 쪽에 알리지 않는다', async () => {
    const fixture = await running();
    let changes = 0;
    fixture.quotes.subscribe(() => {
      changes += 1;
    });

    fixture.quotes.setCondition('NEW_BUILD');
    fixture.lookups.refresh();
    await settle();

    expect(changes).toBe(0);
  });
});

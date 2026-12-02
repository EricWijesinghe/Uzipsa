import { serverMessages } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { MY_CALLS } from '../live/test-live-store';

import { QUOTE_TYPING_DELAY_MS } from './quote-store';
import { setUpDesk } from './test-desk';
import { asked, FIRST, RING_101, RING_102, RING_104 } from './test-quote';

import type { DeskFixture } from './test-desk';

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

describe('견적', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('무엇으로 견적을 내는가', () => {
    it('열린 통화가 없으면 목록의 첫 지역 · 첫 브랜드 · 유입 경로 없음 · 32평 · 신축 입주 · 아파트에서 시작한다', async () => {
      const fixture = await running();

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'gwangju', brandId: 1, inflowSourceId: null },
        basis: null,
        fromCall: false,
        pyeong: 32,
        condition: 'NEW_BUILD',
        housingType: 'APARTMENT',
      });
      expect(asked(fixture)).toStrictEqual([{ regionId: 'gwangju', brandId: '1', ...FIRST }]);
    });

    it('통화 탭이 열리면 그 통화의 지역 · 브랜드 · 유입 경로로 낸다("통화 기준")', async () => {
      const fixture = await running();

      await ring(fixture, RING_102);

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'mokpo', brandId: 2, inflowSourceId: null },
        basis: { regionName: '목포', brandName: '나브랜드', callerNumber: '01012345678' },
        fromCall: true,
      });
      expect(asked(fixture).at(-1)).toStrictEqual({ regionId: 'mokpo', brandId: '2', ...FIRST });
    });

    it('유입 경로가 있는 통화는 유입 경로까지 넣어 묻는다', async () => {
      const fixture = await running();

      await ring(fixture, RING_101);

      expect(asked(fixture).at(-1)).toStrictEqual({
        regionId: 'gwangju',
        brandId: '1',
        inflowSourceId: '5',
        ...FIRST,
      });
    });

    it('통화에 지역이나 브랜드가 없으면 보던 조합을 이어 받는다. 통화 기준이 아니다', async () => {
      const fixture = await running();
      await ring(fixture, RING_102);

      await ring(fixture, RING_104);

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'mokpo', brandId: 2, inflowSourceId: null },
        basis: null,
        fromCall: false,
      });
    });

    it('이어 받은 조합은 그 탭의 것이다. 다른 통화를 보다 돌아와도 그대로다', async () => {
      const fixture = await running();
      await ring(fixture, RING_102, RING_104, RING_101);

      fixture.tabs.select(104);

      expect(fixture.quotes.getState().combo).toStrictEqual({
        regionId: 'mokpo',
        brandId: 2,
        inflowSourceId: null,
      });
    });

    it('지역은 아는데 브랜드를 모르는 통화도 통화 기준이 아니다', async () => {
      const fixture = await running();

      await ring(fixture, {
        ...RING_101,
        payload: { ...RING_101.payload, brandId: null, brandName: null },
      });

      expect(fixture.quotes.getState()).toMatchObject({ basis: null, fromCall: false });
    });

    it('그런 통화에 지역 · 브랜드가 생기면(브랜드를 정하면) 통화 쪽을 따른다', async () => {
      const fixture = await running();
      await ring(fixture, RING_104);

      fixture.live.patchCard(104, {
        regionId: 'mokpo',
        regionName: '목포',
        brandId: 2,
        brandName: '나브랜드',
      });
      await settle();

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'mokpo', brandId: 2 },
        fromCall: true,
      });
    });

    it('상담사가 조합을 직접 골랐으면 통화에 지역 · 브랜드가 생겨도 고른 것을 둔다', async () => {
      const fixture = await running();
      await ring(fixture, RING_104);
      fixture.quotes.setBrand(2);

      fixture.live.patchCard(104, {
        regionId: 'mokpo',
        regionName: '목포',
        brandId: 1,
        brandName: '가브랜드',
      });
      await settle();

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'gwangju', brandId: 2 },
        fromCall: false,
        basis: { brandId: 1 },
      });
    });
  });

  describe('조건 바꾸기', () => {
    it('지역 · 브랜드 · 유입 경로를 바꾸면 그 조합으로 바로 묻고, 통화 기준이 아니게 된다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);

      fixture.quotes.setRegion('mokpo');
      await settle();
      fixture.quotes.setBrand(2);
      await settle();
      fixture.quotes.setInflowSource(6);
      await settle();

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'mokpo', brandId: 2, inflowSourceId: 6 },
        fromCall: false,
        basis: { regionId: 'gwangju' },
      });
      expect(asked(fixture).slice(-3)).toStrictEqual([
        { regionId: 'mokpo', brandId: '1', inflowSourceId: '5', ...FIRST },
        { regionId: 'mokpo', brandId: '2', inflowSourceId: '5', ...FIRST },
        { regionId: 'mokpo', brandId: '2', inflowSourceId: '6', ...FIRST },
      ]);
    });

    it('"통화 기준으로" 되돌리면 통화의 조합으로 돌아간다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);
      fixture.quotes.setBrand(2);
      fixture.quotes.setInflowSource(null);

      fixture.quotes.reset();

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'gwangju', brandId: 1, inflowSourceId: 5 },
        fromCall: true,
      });
    });

    it('다른 조합 표의 칸을 고르면 브랜드와 유입 경로가 같이 바뀐다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);

      fixture.quotes.pick(2, null);
      await settle();

      expect(fixture.quotes.getState().combo).toStrictEqual({
        regionId: 'gwangju',
        brandId: 2,
        inflowSourceId: null,
      });
      expect(asked(fixture).at(-1)).toStrictEqual({ regionId: 'gwangju', brandId: '2', ...FIRST });
    });

    it('평수를 치는 동안에는 묻지 않고, 쉬었을 때의 평수로 한 번 묻는다', async () => {
      const fixture = await running();
      const before = asked(fixture).length;

      fixture.quotes.setPyeong(5);
      await vi.advanceTimersByTimeAsync(QUOTE_TYPING_DELAY_MS - 1);
      fixture.quotes.setPyeong(59);
      await vi.advanceTimersByTimeAsync(QUOTE_TYPING_DELAY_MS - 1);

      expect(asked(fixture)).toHaveLength(before);

      await vi.advanceTimersByTimeAsync(1);

      expect(asked(fixture).slice(before)).toStrictEqual([
        { regionId: 'gwangju', brandId: '1', ...FIRST, pyeong: '59' },
      ]);
    });

    it('상태 · 주거 형태를 바꾸면 바로 묻는다', async () => {
      const fixture = await running();

      fixture.quotes.setCondition('OCCUPIED');
      await settle();
      fixture.quotes.setHousingType('VILLA');
      await settle();

      expect(asked(fixture).at(-1)).toStrictEqual({
        regionId: 'gwangju',
        brandId: '1',
        pyeong: '32',
        condition: 'OCCUPIED',
        housingType: 'VILLA',
      });
    });

    it('같은 조건을 다시 골라도 다시 묻지 않는다', async () => {
      const fixture = await running();
      const before = asked(fixture).length;

      fixture.quotes.setCondition('NEW_BUILD');
      fixture.quotes.setPyeong(32);
      await vi.advanceTimersByTimeAsync(1000);

      expect(asked(fixture)).toHaveLength(before);
    });

    it.each([[null], [0], [10_001], [32.5]])(
      '평수가 %s 이면 묻지 않고 견적을 비운다',
      async (pyeong) => {
        const fixture = await running();
        const before = asked(fixture).length;

        fixture.quotes.setPyeong(pyeong);
        await vi.advanceTimersByTimeAsync(1000);

        expect(fixture.quotes.getState().result).toStrictEqual({ kind: 'empty' });
        expect(asked(fixture)).toHaveLength(before);
      },
    );
  });

  describe('통화 탭마다 따로 기억한다', () => {
    it('탭을 오가면 각자 넣었던 평수 · 상태 · 주거 형태 · 고친 조합이 남아 있다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);
      fixture.quotes.setPyeong(59);
      fixture.quotes.setCondition('OCCUPIED');
      fixture.quotes.setBrand(2);

      await ring(fixture, RING_102);

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'mokpo', brandId: 2 },
        fromCall: true,
        pyeong: 32,
        condition: 'NEW_BUILD',
      });

      fixture.quotes.setHousingType('COMMERCIAL');
      fixture.tabs.select(101);

      expect(fixture.quotes.getState()).toMatchObject({
        combo: { regionId: 'gwangju', brandId: 2, inflowSourceId: 5 },
        fromCall: false,
        pyeong: 59,
        condition: 'OCCUPIED',
        housingType: 'APARTMENT',
      });

      fixture.tabs.select(102);

      expect(fixture.quotes.getState()).toMatchObject({ pyeong: 32, housingType: 'COMMERCIAL' });
    });

    it('열린 통화가 없을 때의 조건도 따로 기억한다', async () => {
      const fixture = await running();
      fixture.quotes.setPyeong(48);
      await ring(fixture, RING_101);

      fixture.tabs.close(101);

      expect(fixture.quotes.getState()).toMatchObject({ pyeong: 48, fromCall: false });
    });

    it('탭을 닫으면 그 통화의 조건은 놓는다. 다시 열면 처음 값에서 시작한다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101, serverMessages.callEnded);
      fixture.quotes.setPyeong(59);
      fixture.tabs.close(101);

      fixture.tabs.open(101);
      await settle();

      expect(fixture.quotes.getState()).toMatchObject({ pyeong: 32, fromCall: true });
    });

    it('앞 탭에서 받아 둔 견적은 돌아왔을 때 바로 보인다 — 다시 묻지 않는다', async () => {
      const fixture = await running();
      await ring(fixture, RING_101);
      await ring(fixture, RING_102);
      const before = asked(fixture).length;

      fixture.tabs.select(101);
      await settle();

      expect(fixture.quotes.getState().result.kind).toBe('ready');
      expect(asked(fixture)).toHaveLength(before);
    });
  });
});

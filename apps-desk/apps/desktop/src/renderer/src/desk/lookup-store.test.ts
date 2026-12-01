import { failure, json, serverResponses, success } from '@desk/api/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { BRANDS } from '../test-app';

import {
  BRAND_LIST,
  INFLOW_SOURCE_LIST,
  QUICK_TAG_LIST,
  REGION_LIST,
  setUpDesk,
  USER_LIST,
} from './test-desk';

import type { DeskFixture } from './test-desk';

async function running(): Promise<DeskFixture> {
  const fixture = setUpDesk();
  await fixture.auth.start();
  await vi.advanceTimersByTimeAsync(0);
  return fixture;
}

function names(fixture: DeskFixture): { brands: string[]; users: string[] } {
  const { brands, users } = fixture.lookups.getState();
  return { brands: brands.map((each) => each.name), users: users.map((each) => each.name) };
}

describe('고르는 메뉴에 쓸 목록', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
    vi.setSystemTime(new Date('2026-11-10T14:00:00+09:00'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('메모 아래의 빠른 태그를 관리자가 정한 순서대로 받아 둔다', async () => {
    const fixture = await running();

    expect(fixture.lookups.getState().quickTags.map((tag) => tag.name)).toStrictEqual([
      '견적만 문의',
      '예약 확정',
    ]);
  });

  it('태그를 못 받았으면 비워 두고 5초 뒤에 다시 받는다. 다른 목록은 그대로 보인다', async () => {
    const fixture = setUpDesk();
    fixture.server.on('GET', QUICK_TAG_LIST, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    await fixture.auth.start();
    await vi.advanceTimersByTimeAsync(0);

    expect(fixture.lookups.getState().quickTags).toStrictEqual([]);
    expect(fixture.lookups.getState().regions).toHaveLength(2);

    fixture.server.on('GET', QUICK_TAG_LIST, () => json(200, serverResponses.quickTags));
    await vi.advanceTimersByTimeAsync(5000);

    expect(fixture.lookups.getState().quickTags).toHaveLength(2);
  });

  it('견적에서 고를 지역과 유입 경로도 받아 둔다', async () => {
    const fixture = await running();
    const { regions, inflowSources } = fixture.lookups.getState();

    expect(regions.map((region) => region.name)).toStrictEqual(['광주', '목포']);
    expect(inflowSources.map((source) => source.name)).toStrictEqual(['네이버', '당근']);
  });

  it('지역을 못 받았으면 다른 목록은 그대로 보이고, 5초 뒤에 다시 받는다', async () => {
    const fixture = setUpDesk();
    fixture.server.on('GET', REGION_LIST, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    await fixture.auth.start();
    await vi.advanceTimersByTimeAsync(0);

    expect(fixture.lookups.getState().regions).toStrictEqual([]);
    expect(fixture.lookups.getState().inflowSources).toHaveLength(2);

    await vi.advanceTimersByTimeAsync(5000);

    expect(fixture.server.count('GET', REGION_LIST)).toBe(2);
  });

  it('로그인하면 브랜드와 상담사를 받아 둔다. 그만둔 사람도 들어 있다', async () => {
    const fixture = await running();

    expect(names(fixture)).toStrictEqual({
      brands: ['가브랜드', '나브랜드'],
      users: ['김상담', '박상담', '이상담'],
    });
    expect(fixture.lookups.getState().users.map((user) => user.active)).toStrictEqual([
      true,
      true,
      false,
    ]);
  });

  it('로그인하지 않았으면 받지 않는다', async () => {
    const fixture = setUpDesk();
    fixture.server.on('POST', '/v1/auth/refresh', () => failure(401, 'REFRESH_TOKEN_INVALID'));

    await fixture.auth.start();
    fixture.lookups.refresh();
    await vi.advanceTimersByTimeAsync(60_000);

    expect(fixture.server.count('GET', BRAND_LIST)).toBe(0);
    expect(fixture.server.count('GET', USER_LIST)).toBe(0);
  });

  it('못 받은 쪽은 5초 뒤에 다시 받는다. 받은 쪽은 그대로 보인다', async () => {
    const fixture = setUpDesk();
    fixture.server.on('GET', USER_LIST, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    await fixture.auth.start();
    await vi.advanceTimersByTimeAsync(0);

    expect(names(fixture)).toStrictEqual({ brands: ['가브랜드', '나브랜드'], users: [] });

    fixture.server.on('GET', USER_LIST, () => json(200, serverResponses.users));
    await vi.advanceTimersByTimeAsync(5000);

    expect(names(fixture).users).toStrictEqual(['김상담', '박상담', '이상담']);
    await vi.advanceTimersByTimeAsync(60_000);
    expect(fixture.server.count('GET', USER_LIST)).toBe(2);
  });

  it('메뉴를 펼칠 때 다시 받는다 — 그 사이 관리자가 바꾼 것이 보인다', async () => {
    const fixture = await running();
    fixture.server.on('GET', BRAND_LIST, () => success([...BRANDS, { id: 3, name: '다브랜드' }]));

    fixture.lookups.refresh();
    await vi.advanceTimersByTimeAsync(0);

    expect(names(fixture).brands).toStrictEqual(['가브랜드', '나브랜드', '다브랜드']);
  });

  it('다시 받다가 못 받아도 앞의 목록은 남는다', async () => {
    const fixture = await running();
    for (const list of [BRAND_LIST, USER_LIST, REGION_LIST, INFLOW_SOURCE_LIST, QUICK_TAG_LIST]) {
      fixture.server.on('GET', list, () => failure(503, 'INTERNAL_SERVER_ERROR'));
    }

    fixture.lookups.refresh();
    await vi.advanceTimersByTimeAsync(0);
    const state = fixture.lookups.getState();

    expect(names(fixture)).toStrictEqual({
      brands: ['가브랜드', '나브랜드'],
      users: ['김상담', '박상담', '이상담'],
    });
    expect(state.regions).toHaveLength(2);
    expect(state.inflowSources).toHaveLength(2);
    expect(state.quickTags).toHaveLength(2);
  });

  it('로그아웃하면 비우고 더 받지 않는다', async () => {
    const fixture = await running();

    await fixture.auth.logout();
    await vi.advanceTimersByTimeAsync(60_000);

    expect(names(fixture)).toStrictEqual({ brands: [], users: [] });
    expect(fixture.server.count('GET', BRAND_LIST)).toBe(1);
  });
});

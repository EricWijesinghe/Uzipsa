import { describe, expect, it } from 'vitest';

import { createServerClock } from './server-clock';

describe('서버 시계', () => {
  it('맞추기 전에는 PC 시계 그대로다', () => {
    const clock = createServerClock(() => 1_000);

    expect(clock.now().getTime()).toBe(1_000);
    expect(clock.offsetMs()).toBe(0);
  });

  it('PC 시계가 느리면 그만큼 앞당겨 읽고, 시간이 흘러도 차이를 지킨다', () => {
    let local = 1_000;
    const clock = createServerClock(() => local);

    clock.sync(new Date(31_000));
    local = 6_000;

    expect(clock.offsetMs()).toBe(30_000);
    expect(clock.now().getTime()).toBe(36_000);
  });

  it('PC 시계가 빠르면 늦춰 읽는다. 가장 최근에 맞춘 값이 이긴다', () => {
    const clock = createServerClock(() => 50_000);

    clock.sync(new Date(70_000));
    clock.sync(new Date(48_000));

    expect(clock.offsetMs()).toBe(-2_000);
    expect(clock.now().getTime()).toBe(48_000);
  });
});

import { describe, expect, it } from 'vitest';

import { defaultWindowState, restoreWindowState } from './window-state';

import type { Area } from './window-state';

const FULL_HD: Area = { x: 0, y: 0, width: 1920, height: 1032 };
const SECOND: Area = { x: 1920, y: 0, width: 1280, height: 984 };
const LAPTOP: Area = { x: 0, y: 0, width: 1366, height: 720 };

describe('창 위치 · 크기 되살리기', () => {
  it('처음 띄울 때는 1440 × 900 이고, 화면이 작으면 화면에 맞춘다', () => {
    expect(defaultWindowState(FULL_HD)).toStrictEqual({
      width: 1440,
      height: 900,
      maximized: false,
    });
    expect(defaultWindowState(LAPTOP)).toStrictEqual({
      width: 1286,
      height: 672,
      maximized: false,
    });
  });

  it('아주 작은 화면에서도 최소 크기 아래로는 내려가지 않는다', () => {
    expect(defaultWindowState({ x: 0, y: 0, width: 600, height: 400 })).toMatchObject({
      width: 640,
      height: 480,
    });
  });

  it('저장한 것이 없거나 깨져 있으면 기본 크기로 띄운다', () => {
    const fallback = defaultWindowState(FULL_HD);

    expect(restoreWindowState(null, [FULL_HD], FULL_HD)).toStrictEqual(fallback);
    expect(restoreWindowState('1440x900', [FULL_HD], FULL_HD)).toStrictEqual(fallback);
    expect(restoreWindowState({ width: 'wide', height: 900 }, [FULL_HD], FULL_HD)).toStrictEqual(
      fallback,
    );
    expect(
      restoreWindowState({ width: Number.NaN, height: 900 }, [FULL_HD], FULL_HD),
    ).toStrictEqual(fallback);
  });

  it('저장한 위치 · 크기 · 최대화 여부를 그대로 되살린다', () => {
    const saved = { x: 100, y: 60, width: 1200, height: 800, maximized: true };

    expect(restoreWindowState(saved, [FULL_HD], FULL_HD)).toStrictEqual(saved);
  });

  it('두 번째 모니터에 있던 창은 그 모니터에 되살린다', () => {
    const saved = { x: 2000, y: 40, width: 1000, height: 700, maximized: false };

    expect(restoreWindowState(saved, [FULL_HD, SECOND], FULL_HD)).toStrictEqual(saved);
  });

  it('창이 있던 모니터가 없어졌으면 크기만 살리고 위치는 비운다(가운데에 뜬다)', () => {
    const saved = { x: 2000, y: 40, width: 1000, height: 700, maximized: false };

    expect(restoreWindowState(saved, [FULL_HD], FULL_HD)).toStrictEqual({
      width: 1000,
      height: 700,
      maximized: false,
    });
  });

  it('제목 표시줄이 화면 위나 아래로 벗어나 잡을 수 없으면 가운데로 옮긴다', () => {
    const above = { x: 100, y: -200, width: 1000, height: 700, maximized: false };
    const below = { x: 100, y: 1020, width: 1000, height: 700, maximized: false };

    expect(restoreWindowState(above, [FULL_HD], FULL_HD)).not.toHaveProperty('x');
    expect(restoreWindowState(below, [FULL_HD], FULL_HD)).not.toHaveProperty('x');
  });

  it('해상도가 낮아져 창이 화면보다 크면 화면 크기로 줄이고, 최소 크기보다 작게 저장돼 있으면 키운다', () => {
    const big = { x: 0, y: 0, width: 1900, height: 1000, maximized: false };
    const tiny = { x: 0, y: 0, width: 200, height: 100, maximized: false };

    expect(restoreWindowState(big, [LAPTOP], LAPTOP)).toMatchObject({ width: 1366, height: 720 });
    expect(restoreWindowState(tiny, [FULL_HD], FULL_HD)).toMatchObject({ width: 640, height: 480 });
  });

  it('위치 없이 저장된 것은 크기만 되살린다', () => {
    expect(restoreWindowState({ width: 1000, height: 700 }, [FULL_HD], FULL_HD)).toStrictEqual({
      width: 1000,
      height: 700,
      maximized: false,
    });
  });
});

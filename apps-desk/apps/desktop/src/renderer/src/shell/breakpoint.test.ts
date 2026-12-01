import { describe, expect, it } from 'vitest';

import { breakpointOf } from './breakpoint';

describe('창 폭에 따른 단계', () => {
  it.each([
    [1920, 'wide'],
    [1320, 'wide'],
    [1319, 'mid'],
    [900, 'mid'],
    [899, 'narrow'],
    [720, 'narrow'],
    [719, 'compact'],
    [640, 'compact'],
  ] as const)('폭 %i 은 %s', (width, expected) => {
    expect(breakpointOf(width)).toBe(expected);
  });
});

import { describe, expect, it } from '@jest/globals';

import { contrast, light, TEXT_CONTRAST } from '@uzipsa/ui';

import { NAV_ON_TEXT } from '../src/kit';

describe('console colour contrast', () => {
  it('keeps the selected nav label at AA on the selection tint, which the brand teal missed', () => {
    expect(contrast(light.brand, light.primaryTint)).toBeLessThan(TEXT_CONTRAST);
    expect(contrast(NAV_ON_TEXT, light.primaryTint)).toBeGreaterThanOrEqual(TEXT_CONTRAST);
  });
});

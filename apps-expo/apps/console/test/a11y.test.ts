import { describe, expect, it } from '@jest/globals';

import { contrast, light, TEXT_CONTRAST } from '@uzipsa/ui';

import { NAV_ON_TEXT } from '../src/kit';

describe('console colour contrast', () => {
  it('keeps the selected nav label (ink, design v1.9) and the brand blue at AA on the selection tint', () => {
    expect(contrast(light.brand, light.primaryTint)).toBeGreaterThanOrEqual(TEXT_CONTRAST);
    expect(contrast(NAV_ON_TEXT, light.primaryTint)).toBeGreaterThanOrEqual(TEXT_CONTRAST);
  });
});

import { describe, expect, it } from '@jest/globals';

import { contrast, LARGE_TEXT_CONTRAST } from '@uzipsa/ui';
import { composite, GLASS_TEXT, glassAlpha } from '@uzipsa/ui/src/glass';

import { TAB_TINT } from '../src/kit';

describe('team tab bar colours on glass', () => {
  it('labels use only the glass text colours, whose AA the glass tests hold', () => {
    expect(GLASS_TEXT).toContain(TAB_TINT.active);
    expect(GLASS_TEXT).toContain(TAB_TINT.inactive);
  });

  it('inactive glyphs keep 3:1 over the thinnest bar tint on a black backdrop', () => {
    const thinnest = Math.min(...Object.values(glassAlpha.bar));
    expect(contrast(TAB_TINT.glyphOff, composite(thinnest, '#000000'))).toBeGreaterThanOrEqual(LARGE_TEXT_CONTRAST);
  });
});

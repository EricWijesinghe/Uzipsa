import { describe, expect, it, jest } from '@jest/globals';
import { contrast, LARGE_TEXT_CONTRAST, light, readableOn, TEXT_CONTRAST } from '../src/tokens';

describe('readableOn', () => {
  it('puts dark ink on the bright fill, where white is too faint', () => {
    expect(contrast(light.fill, '#FFFFFF')).toBeLessThan(LARGE_TEXT_CONTRAST);
    expect(readableOn(light.fill)).toBe(light.ink);
    expect(contrast(light.fill, readableOn(light.fill))).toBeGreaterThanOrEqual(4.5);
  });
  it('keeps white on dark fills', () => {
    expect(readableOn(light.brand)).toBe('#FFFFFF');
    expect(readableOn('#000000')).toBe('#FFFFFF');
  });
  it('uses ink on light fills', () => {
    expect(readableOn('#FFFFFF')).toBe(light.ink);
  });
  it('gives button labels the normal-text contrast, not the large-text one', () => {
    // #2196F3: white is ~3.1:1 (large text only), so the label is ink.
    expect(contrast('#2196F3', '#FFFFFF')).toBeGreaterThan(LARGE_TEXT_CONTRAST);
    expect(contrast('#2196F3', '#FFFFFF')).toBeLessThan(TEXT_CONTRAST);
    expect(readableOn('#2196F3')).toBe(light.ink);
    expect(contrast('#2196F3', readableOn('#2196F3'))).toBeGreaterThan(contrast('#2196F3', '#FFFFFF'));
    // A mid tone where neither reaches 4.5 takes the better of the two.
    expect(readableOn('#808080')).toBe(
      contrast('#808080', light.ink) >= contrast('#808080', '#FFFFFF') ? light.ink : '#FFFFFF',
    );
  });
  it('rejects anything but #RRGGBB', () => {
    expect(() => readableOn('cyan')).toThrow();
  });
});

describe('contrast', () => {
  it('matches the WCAG reference values', () => {
    expect(contrast('#000000', '#FFFFFF')).toBeCloseTo(21, 5);
    expect(contrast('#FFFFFF', '#FFFFFF')).toBeCloseTo(1, 5);
    // brand teal used for text on white must pass body contrast
    expect(contrast(light.brand, '#FFFFFF')).toBeGreaterThanOrEqual(4.5);
  });
});

describe('keepAll', () => {
  // jest.setup.js stubs it for screen tests; the real one is checked here.
  const { keepAll } = jest.requireActual<typeof import('../src/keep-all')>('../src/keep-all');
  it('joins Hangul syllables so lines break between words only', () => {
    expect(keepAll('주방 청소')).toBe('주⁠방 청⁠소');
    expect(keepAll('AB 12')).toBe('AB 12');
  });
});

import { afterAll, beforeAll, describe, expect, it } from '@jest/globals';
import en from '../src/locales/en.json';
import ko from '../src/locales/ko.json';
import { initI18n } from '../src';
import { installPluralRules, pluralCategory, PluralRulesLite } from '../src/plural-rules';

// Phones run Hermes, which has no Intl.PluralRules: every key renders here with the native one taken away.
const native = Intl.PluralRules;
const i18n = initI18n('ko');

beforeAll(() => {
  Object.defineProperty(Intl, 'PluralRules', { value: undefined, configurable: true, writable: true });
  expect(installPluralRules()).toBe(true);
});
afterAll(() => {
  Object.defineProperty(Intl, 'PluralRules', { value: native, configurable: true, writable: true });
});

const tables: Record<'ko' | 'en', Record<string, string>> = { ko, en };
const argNames = (msg: string) => [...new Set([...msg.matchAll(/\{\s*([A-Za-z_]\w*)\s*[,}]/g)].map((m) => m[1]))];
// A left-over brace, a lone plural count sign or an ICU keyword means the message reached the screen unformatted.
// A # joined to a word is copy, not ICU: colours like #2F6BE3 and #RRGGBB.
const RAW = /[{}]|#(?!\w)|\b(plural|selectordinal)\b/;

describe.each(['ko', 'en'] as const)('every %s message', (lang) => {
  it.each([1, 5])('renders with %d for each placeholder, never as raw ICU or its key', (n) => {
    const fixed = i18n.getFixedT(lang);
    const bad = Object.entries(tables[lang])
      .map(([key, msg]) => {
        const params = Object.fromEntries(argNames(msg).map((a) => [a, n]));
        return [key, fixed(key, params)] as const;
      })
      .filter(([key, out]) => typeof out !== 'string' || out === key || RAW.test(out));
    expect(bad).toEqual([]);
  });
});

describe('plural rules without the engine', () => {
  it('picks the English and Korean forms', () => {
    expect([0, 1, 2, 5].map((n) => pluralCategory('en', n))).toEqual(['other', 'one', 'other', 'other']);
    expect([1, 2, 3, 4, 11, 12, 13, 21, 22, 23].map((n) => pluralCategory('en', n, 'ordinal'))).toEqual([
      'one',
      'two',
      'few',
      'other',
      'other',
      'other',
      'other',
      'one',
      'two',
      'few',
    ]);
    expect(pluralCategory('ko', 1)).toBe('other');
    expect(new PluralRulesLite('en-US').resolvedOptions().pluralCategories).toEqual(['one', 'other']);
    expect(new PluralRulesLite(['ko']).select('1')).toBe('other');
  });
  it('formats the coupon count on the More screen', () => {
    const t = i18n.getFixedT('en');
    expect([0, 1, 5].map((n) => t('moreCouponCount', { n }))).toEqual(['0 coupons', '1 coupon', '5 coupons']);
  });
  it('leaves an engine that has its own rules alone', () => {
    expect(installPluralRules({ PluralRules: native })).toBe(false);
  });
});

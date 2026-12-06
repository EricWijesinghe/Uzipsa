import { afterAll, afterEach, beforeAll, describe, expect, it } from '@jest/globals';
import { screen } from '@testing-library/react-native';
import { StyleSheet } from 'react-native';

import { i18next } from '@uzipsa/i18n';
import { installPluralRules } from '@uzipsa/i18n/src/plural-rules';

import More from '../app/(tabs)/more';
import { setup, type Server } from './harness';

// Phones run Hermes, which has no Intl.PluralRules: the More screen renders here the same way.
const native = Intl.PluralRules;
beforeAll(() => {
  Object.defineProperty(Intl, 'PluralRules', { value: undefined, configurable: true, writable: true });
  installPluralRules();
});
afterAll(() => {
  Object.defineProperty(Intl, 'PluralRules', { value: native, configurable: true, writable: true });
});
afterEach(() => i18next.changeLanguage('ko'));

const coupons = (n: number): Server => {
  const list = Array.from({ length: n }, (_, i) => ({
    id: `c${i}`,
    name: 'welcome_any',
    amount: 5000,
    expires_at: '2099-01-01T00:00:00Z',
  }));
  return (call) => {
    if (call.method === 'GET' && call.path === '/v1/me') return { body: { name: '데모', phone: '01000000000' } };
    if (call.method === 'GET' && call.path === '/v1/me/coupons') return { body: list };
    return { body: {} };
  };
};

const CASES: [lang: string, label: string, counts: [n: number, text: string][]][] = [
  [
    'ko',
    '쿠폰',
    [
      [0, '0장'],
      [1, '1장'],
      [5, '5장'],
    ],
  ],
  [
    'en',
    'Coupons',
    [
      [0, '0 coupons'],
      [1, '1 coupon'],
      [5, '5 coupons'],
    ],
  ],
];

describe.each(CASES)('더보기 coupon row in %s', (lang, label, counts) => {
  it.each(counts)('shows %d coupons as "%s"', async (n, text) => {
    await i18next.changeLanguage(lang);
    await setup({ more: More }, coupons(n), '/more');
    const count = await screen.findByText(text);
    // One line, cut with an ellipsis if it is long, so the label beside it keeps its width.
    expect(count.props.numberOfLines).toBe(1);
    expect(screen.getByText(label)).toBeTruthy();
    expect(screen.queryByText(/[{}#]|plural/)).toBeNull();
    expect(StyleSheet.flatten(count.props.style).flexShrink).toBe(1);
  });
});

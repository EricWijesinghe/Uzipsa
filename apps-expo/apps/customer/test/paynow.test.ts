import { describe, expect, it } from '@jest/globals';

import type { CheckoutIntent } from '@uzipsa/api';

import { checkIntent, maxPoints, payNowAmounts, pointsFromInput } from '../src/paynow';

const wallet = (balance: number, max_use_bps: number, enabled = true) => ({ enabled, balance, max_use_bps });
const intent = (total: number, points: number, amount = total - points): CheckoutIntent => ({
  id: 'ck1',
  total,
  points,
  amount,
  order_name: '청소 예약',
  method: 'card',
  gateway: 'tosspayments',
  channel_key: '',
});

describe('pay-now points', () => {
  it('caps points at the balance, the programme cap (floored) and 1 won short of the total', () => {
    expect(maxPoints(45_000, wallet(100_000, 1_000))).toBe(4_500);
    expect(maxPoints(45_005, wallet(100_000, 1_000))).toBe(4_500);
    expect(maxPoints(45_000, wallet(3_000, 1_000))).toBe(3_000);
    expect(maxPoints(45_000, wallet(100_000, 10_000))).toBe(44_999);
  });

  it('offers no points while the programme is off, the wallet failed to load, or nothing is due', () => {
    expect(maxPoints(45_000, wallet(100_000, 1_000, false))).toBe(0);
    expect(maxPoints(45_000, null)).toBe(0);
    expect(maxPoints(0, wallet(100_000, 10_000))).toBe(0);
    expect(maxPoints(1, wallet(100_000, 10_000))).toBe(0);
  });

  it('reads the typed points as digits held between 0 and the cap', () => {
    expect(pointsFromInput('1,200', 4_500)).toBe(1_200);
    expect(pointsFromInput('99999', 4_500)).toBe(4_500);
    expect(pointsFromInput('', 4_500)).toBe(0);
    expect(pointsFromInput('-5', 4_500)).toBe(5);
    expect(pointsFromInput('9'.repeat(30), 4_500)).toBe(4_500);
  });
});

describe('pay-now amounts', () => {
  it('shows the coupon and points off the server price, the due being the server total less points', () => {
    const price = { list_price: 50_000, multi_discount: 5_000, discount: 5_000, total: 40_000 };
    expect(payNowAmounts(price, 1_000)).toEqual({ before: 45_000, coupon: 5_000, points: 1_000, due: 39_000 });
  });

  it('a coupon covering the whole price leaves nothing due', () => {
    const price = { list_price: 45_000, multi_discount: 0, discount: 45_000, total: 0 };
    expect(payNowAmounts(price, 0).due).toBe(0);
  });
});

describe('the checkout matches the price shown', () => {
  it('passes the checkout for the shown total and points', () => {
    expect(checkIntent(intent(40_000, 500), 40_000, 500).amount).toBe(39_500);
  });

  it('refuses another server total, other points or another amount as a price change', () => {
    const refusal = (f: () => unknown) => {
      try {
        f();
      } catch (e) {
        return (e as { code?: string }).code;
      }
      return null;
    };
    expect(refusal(() => checkIntent(intent(41_000, 500), 40_000, 500))).toBe('price_changed');
    expect(refusal(() => checkIntent(intent(40_000, 0), 40_000, 500))).toBe('price_changed');
    expect(refusal(() => checkIntent(intent(40_000, 500, 40_000), 40_000, 500))).toBe('price_changed');
  });
});

// Pay-now coupons and points (switch pay_now_discounts): the amounts the screen shows and the checks before Toss.
// The server is the only price authority: these never compute a price, they cap the points and check the answers.

import type { BookingPrice, CheckoutIntent, Wallet } from '@uzipsa/api';

const BASIS_POINTS = 10_000;

const priceChanged = () => Object.assign(new Error('price_changed'), { code: 'price_changed' });

/**
 * Most points this payment takes: the balance, the programme's cap (floored, so never above the server's) and at
 * least 1 won left for Toss (the server refuses points covering the total). 0 while points are off or not loaded.
 */
export function maxPoints(total: number, wallet: Wallet | null): number {
  if (!wallet?.enabled || total <= 1) return 0;
  const cap = Math.floor((total * wallet.max_use_bps) / BASIS_POINTS);
  return Math.max(0, Math.min(wallet.balance, cap, total - 1));
}

/** What the customer typed in the points field, digits only, held between 0 and `max`. */
export function pointsFromInput(text: string, max: number): number {
  const n = Number(text.replace(/\D/g, '') || '0');
  return Number.isSafeInteger(n) ? Math.min(Math.max(0, n), max) : max;
}

/** The amounts on the pay-now screen, all from the server's price. `coupon` is what the coupon or welcome offer took. */
export function payNowAmounts(price: BookingPrice, points: number) {
  return {
    before: price.list_price - price.multi_discount,
    coupon: price.discount,
    points,
    due: price.total - points,
  };
}

/**
 * The checkout must be for the price shown: `total` is the server's price the screen showed, `points` what was asked.
 * Anything else is refused as a price change before the Toss page opens; Toss then charges `intent.amount`.
 */
export function checkIntent(intent: CheckoutIntent, total: number, points: number): CheckoutIntent {
  if (intent.total !== total || intent.points !== points || intent.amount !== total - points) throw priceChanged();
  return intent;
}

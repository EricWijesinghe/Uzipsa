// Consultation request body and the coupons a payment can use.

export interface ConsultDraft {
  service_code: string;
  unit_index?: number | null;
  /** Counts services: one count per catalogue option. */
  counts?: readonly number[];
  address_id: string;
  /** Wished day and hour; staff confirm the real visit in the payment request. */
  visit_date: string;
  start_hour: number;
  /** Quote services: the answers of the question steps. */
  answers?: Record<string, unknown>;
}

/**
 * `POST /bookings` body for Version 1: always a consultation (`consult: true`), no payment method, no coupon (the
 * coupon is picked when paying the payment request).
 */
export function consultBody(d: ConsultDraft) {
  return {
    service_code: d.service_code,
    unit_index: d.unit_index ?? null,
    ...(d.counts ? { counts: [...d.counts] } : {}),
    address_id: d.address_id,
    visit_date: d.visit_date,
    start_hour: d.start_hour,
    coupon_id: null,
    consult: true,
    ...(d.answers ? { answers: d.answers } : {}),
  };
}

export interface Coupon {
  id: string;
  name: string;
  amount: number;
  service_code?: string | null;
  expires_at: string;
  used_booking_id?: string | null;
}

export const couponUsable = (c: Coupon, now: Date = new Date()) =>
  !c.used_booking_id && new Date(c.expires_at).getTime() > now.getTime();

/**
 * Coupons the customer can put on a booking's payment, largest first: usable ones for its service (or any service),
 * plus the one this booking already holds, so it can be kept or swapped.
 */
export function couponsFor(
  coupons: readonly Coupon[],
  { serviceCode, bookingId, now = new Date() }: { serviceCode: string; bookingId: string; now?: Date },
): Coupon[] {
  return coupons
    .filter(
      (c) =>
        c.used_booking_id === bookingId ||
        (couponUsable(c, now) && (c.service_code == null || c.service_code === serviceCode)),
    )
    .sort((a, b) => b.amount - a.amount);
}

/** What a coupon takes off a price: never more than the price. */
export const couponDiscount = (amount: number, price: number) => Math.max(0, Math.min(amount, price));

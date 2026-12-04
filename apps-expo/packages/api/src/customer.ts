// Customer app calls for Version 1 (expo-port 01 §5). Paths are the server's; bodies follow the V1 contract (§5.3).
// Not here on purpose: saved cards (`/bookings/{id}/deposit` with a card), referral, rescheduling,
// cash receipts, social sign-in (00-plan §11 "Not ported in V1").

import { consultBody, type ConsultDraft, type Coupon, type Service, type ServiceGroup } from '@uzipsa/domain';

import type { Api } from './client';
import { isApiError } from './errors';
import { call, page, type UploadFile, upload } from './http';
import {
  bookingPriceSchema,
  bookingSchema,
  cancelPreviewSchema,
  checkoutIntentSchema,
  checkoutResultSchema,
  couponResultSchema,
  depositResultSchema,
  type Address,
  type AddressInput,
  type Booking,
  type ChatMessage,
  type ChatThread,
  type CheckoutIntent,
  type CheckoutResult,
  type Consents,
  type ContentItem,
  type Json,
  type Me,
  type Slot,
  walletSchema,
} from './v1';

const id = encodeURIComponent;

// ---- account ----
export const getMe = (api: Api) => call<Me>(api, 'GET', '/v1/me');
export const updateMe = (api: Api, patch: { name: string } | { email: string } | { locale: string }) =>
  call(api, 'PATCH', '/v1/me', { body: patch });
export const deleteMe = (api: Api) => call(api, 'DELETE', '/v1/me');
export const getConsents = (api: Api) => call<Consents>(api, 'GET', '/v1/me/consents');
export const putConsents = (api: Api, items: { kind: string; granted: boolean; version: string }[]) =>
  call<Consents>(api, 'PUT', '/v1/me/consents', { body: { consents: items } }); // the server's ConsentUpdate field
export const exportMe = (api: Api) => call<Json>(api, 'GET', '/v1/me/export');
export const getFeatures = (api: Api) => call<Json>(api, 'GET', '/v1/features');

export const listAddresses = (api: Api) => call<Address[]>(api, 'GET', '/v1/me/addresses');
export const createAddress = (api: Api, a: AddressInput) => call<Address>(api, 'POST', '/v1/me/addresses', { body: a });
export const updateAddress = (api: Api, addressId: string, a: AddressInput) =>
  call<Address>(api, 'PUT', `/v1/me/addresses/${id(addressId)}`, { body: a });
export const deleteAddress = (api: Api, addressId: string) => call(api, 'DELETE', `/v1/me/addresses/${id(addressId)}`);
/** 503 when the server has no address-search key: the form then takes typed input. */
export const searchAddress = (api: Api, q: string, pageNo = 1) =>
  call<{ results: Json[] }>(api, 'GET', '/v1/address/search', { query: { q, page: pageNo } });

export const listCoupons = (api: Api) => call<Coupon[]>(api, 'GET', '/v1/me/coupons');
/** 배너에서 받기 (x07a): once per customer; `claimed` false means this customer already has it. 404 when it is over. */
export const claimCouponKind = (api: Api, kindId: string) =>
  call<{ claimed: boolean }>(api, 'POST', `/v1/me/coupon-kinds/${id(kindId)}/claim`);

export const listNotifications = (api: Api, cursor?: string | null) =>
  page<Json>(api, '/v1/me/notifications', { cursor });
export const markNotificationsRead = (api: Api) => call(api, 'POST', '/v1/me/notifications/read');

/** The native FCM/APNs token (not an Expo push token: the server sends through FCM directly). */
export const registerPushToken = (api: Api, token: string, platform: 'ios' | 'android') =>
  call(api, 'POST', '/v1/me/push-token', { body: { token, platform } });
export const deletePushToken = (api: Api, token: string) =>
  call(api, 'DELETE', '/v1/me/push-token', { body: { token } });

// ---- catalogue ----
export const listServices = (api: Api) => call<Service[]>(api, 'GET', '/v1/services');
export const listServiceGroups = (api: Api) => call<{ groups: ServiceGroup[] }>(api, 'GET', '/v1/service-groups');
export const getSlots = (api: Api, date: string, quote: boolean) =>
  call<Slot[]>(api, 'GET', '/v1/slots', { query: { date, quote } });
export const estimateQuote = (api: Api, answers: Json) =>
  call<Json>(api, 'POST', '/v1/quote/estimate', { body: answers });

// ---- bookings ----
export const listBookings = (api: Api, cursor?: string | null) =>
  page<Booking>(api, '/v1/bookings', { cursor }, bookingSchema);
export const getBooking = (api: Api, bookingId: string) =>
  call(api, 'GET', `/v1/bookings/${id(bookingId)}`, { schema: bookingSchema });

/**
 * 상담 신청: status 0 with the shown estimate, a chat thread and `consultation_received`. 409 `too_many_open_requests`
 * (three open), `slot_full`, `studio_too_large`, `date_out_of_range`.
 */
export const requestConsultation = (api: Api, draft: ConsultDraft) =>
  call(api, 'POST', '/v1/bookings', { body: consultBody(draft), idempotent: true, schema: bookingSchema });

/**
 * Puts a coupon on the sent price (null removes it). 409 `quote_not_sent`, `already_confirmed`. It only sets the amount
 * due; a due of 0 is confirmed by `confirmCovered`.
 */
export const applyCoupon = (api: Api, bookingId: string, couponId: string | null) =>
  call(api, 'POST', `/v1/bookings/${id(bookingId)}/coupon`, {
    body: { coupon_id: couponId },
    schema: couponResultSchema,
  });

/**
 * Confirms a payment request a coupon covers in full (amount due 0): nothing is charged, so no card. The expected
 * amounts and card bind the call to what the customer saw (409 `price_changed` otherwise). The answer must be a
 * confirmed booking.
 */
export const confirmCovered = (
  api: Api,
  bookingId: string,
  seen: { expected_final_price: number; expected_quote_message_id: string },
) =>
  call(api, 'POST', `/v1/bookings/${id(bookingId)}/deposit`, {
    body: { payment_method_id: null, expected_deposit: 0, ...seen },
    idempotent: true,
    schema: depositResultSchema,
  });

export const cancelPreview = (api: Api, bookingId: string) =>
  call(api, 'GET', `/v1/bookings/${id(bookingId)}/cancel-preview`, { schema: cancelPreviewSchema });
/** Refunds automatically per policy. 409 `fee_changed`: preview again. */
export const cancelBooking = (api: Api, bookingId: string, acceptedFee: number, reason?: string) =>
  call(api, 'POST', `/v1/bookings/${id(bookingId)}/cancel`, {
    body: { accepted_fee: acceptedFee, ...(reason ? { reason } : {}) },
    idempotent: true,
  });
export const saveNotes = (api: Api, bookingId: string, notes: { entry: string; parking: string; other: string }) =>
  call(api, 'PUT', `/v1/bookings/${id(bookingId)}/notes`, { body: notes });
/** 409 `not_completed`. Photos are `upload()` URLs (up to 5). */
export const submitReview = (api: Api, bookingId: string, review: { rating: number; body: string; photos: string[] }) =>
  call(api, 'POST', `/v1/bookings/${id(bookingId)}/review`, { body: review, idempotent: true });
export const reportReview = (api: Api, bookingId: string, reason: string, note: string) =>
  call(api, 'POST', `/v1/reviews/${id(bookingId)}/report`, { body: { reason, note } });

// ---- payment (Toss Payments only) ----
export const paymentMethods = (api: Api) =>
  call<{ code: string; flow: 'billing' | 'checkout'; gateway: string }[]>(api, 'GET', '/v1/payments/methods', {
    query: { gateways: 'tosspayments' },
  });

export interface PayStart {
  booking_id: string;
  method: string;
  /** Amount due after the coupon (`applyCoupon` answer `deposit`); a mismatch is 409 `price_changed`. */
  expected_deposit: number;
  expected_final_price: number;
  expected_quote_message_id: string;
}

/** Opens a checkout for the full amount due. The answer holds the Toss client key for the hosted page. */
export const startCheckout = (api: Api, p: PayStart) =>
  call(api, 'POST', '/v1/checkouts', {
    body: { kind: 'deposit', ...p },
    idempotent: true,
    schema: checkoutIntentSchema,
  });

/** Opens a checkout for the 잔금 the server asked for after the work (deposit_mode percent). */
export const startBalanceCheckout = (api: Api, bookingId: string, method: string) =>
  call(api, 'POST', '/v1/checkouts', {
    body: { kind: 'balance', booking_id: bookingId, method },
    idempotent: true,
    schema: checkoutIntentSchema,
  });

/**
 * Pay-now extras (switch pay_now_discounts): the coupon, the points to use and the total the customer was shown, which
 * the server checks against its own price (409 `price_changed`).
 */
export interface PayNowExtras {
  couponId?: string | null;
  expectedTotal?: number;
  points?: number;
}

const payNowBooking = (draft: ConsultDraft, couponId?: string | null) => ({
  ...consultBody(draft),
  consult: false,
  coupon_id: couponId ?? null,
});

/**
 * Pay-now (owner switch consult_first off): opens a checkout for a new fixed-price booking. The server sets the price;
 * the answer's `amount` is the final amount the Toss page charges. 400 `consultation_required` while the switch is on.
 */
export const startBookingCheckout = (api: Api, method: string, draft: ConsultDraft, extras: PayNowExtras = {}) =>
  call(api, 'POST', '/v1/checkouts', {
    body: {
      kind: 'booking',
      method,
      booking: payNowBooking(draft, extras.couponId),
      ...(extras.expectedTotal === undefined ? {} : { expected_total: extras.expectedTotal }),
      ...(extras.points ? { points: extras.points } : {}),
    },
    idempotent: true,
    schema: checkoutIntentSchema,
  });

/** The server's price for a pay-now draft with its coupon, read-only. 400 `quote_not_payable` for quote services. */
export const bookingPrice = (api: Api, draft: ConsultDraft, couponId: string | null) =>
  call(api, 'POST', '/v1/bookings/price', { body: payNowBooking(draft, couponId), schema: bookingPriceSchema });

export const myPoints = (api: Api) => call(api, 'GET', '/v1/me/points', { schema: walletSchema });

/**
 * Pay-now with nothing to pay (switch pay_now_discounts): the coupon covers the whole price, so no method. The server
 * books it only if its price is 0 too (409 `price_changed`); the answer must be a confirmed booking.
 */
export const bookCovered = (api: Api, draft: ConsultDraft, couponId: string | null) =>
  call(api, 'POST', '/v1/bookings', {
    body: { ...payNowBooking(draft, couponId), expected_total: 0 },
    idempotent: true,
    schema: depositResultSchema,
  });

/** 409 `payment_pending`: ask again; `slot_full` after payment shows as paid but slot taken. */
export const confirmCheckout = (api: Api, checkoutId: string, paymentId: string) =>
  call(api, 'POST', `/v1/checkouts/${id(checkoutId)}/confirm`, {
    body: { payment_id: paymentId },
    idempotent: true,
    schema: checkoutResultSchema,
  });

const CONFIRM_BACKOFF_MS = [1_000, 2_000, 4_000];
const retryable = (e: unknown) =>
  isApiError(e) &&
  (e.status === 0 || e.status >= 500 || e.code === 'payment_pending' || e.code === 'idempotency_in_progress');

/**
 * Confirms with retries after 1, 2 and 4 s while the answer is missing or pending. `pending` means: keep the
 * payment as pending (never offer 결제하기 again) and poll later. Other errors are final and thrown.
 */
export async function confirmWithRetry(
  api: Api,
  checkoutId: string,
  paymentId: string,
  sleep: (ms: number) => Promise<void> = (ms) => new Promise((r) => setTimeout(r, ms)),
): Promise<CheckoutResult | { status: 'pending' }> {
  for (let attempt = 0; ; attempt += 1) {
    try {
      return await confirmCheckout(api, checkoutId, paymentId);
    } catch (e) {
      const wait = CONFIRM_BACKOFF_MS[attempt];
      if (!retryable(e)) throw e;
      if (wait === undefined) return { status: 'pending' };
      await sleep(wait);
    }
  }
}

export const awaitingDeposits = (api: Api) =>
  call<Json[]>(api, 'GET', '/v1/checkouts', { query: { status: 'awaiting_deposit' } });

/**
 * Address of the server's hosted Toss page for a WebView. The page confirms with Toss and ends on `/pay/done.html`
 * (a `code` parameter there means failed or cancelled). `app` is the return scheme for card apps, e.g. `uzipsapay://`.
 */
export function tossPayUrl(
  api: Api,
  c: CheckoutIntent,
  opts: { name?: string; phone?: string; back?: string; app?: string } = {},
): string {
  const q = new URLSearchParams({
    checkout: c.id,
    channel: c.channel_key,
    amount: String(c.amount),
    method: c.method,
    name: opts.name ?? c.order_name,
  });
  for (const k of ['phone', 'back', 'app'] as const) if (opts[k]) q.set(k, opts[k]);
  return `${api.baseUrl}/pay/toss.html?${q.toString()}`;
}

// ---- chat ----
export const listThreads = (api: Api, cursor?: string | null) => page<ChatThread>(api, '/v1/chat/threads', { cursor });
export const createThread = (api: Api, topic: string, bookingId?: string) =>
  call<ChatThread>(api, 'POST', '/v1/chat/threads', {
    body: { topic, ...(bookingId ? { booking_id: bookingId } : {}) },
  });
/** Oldest first; `before` (a message's created_at) loads the page above. */
export const listMessages = (api: Api, threadId: string, before?: string, limit = 50) =>
  call<ChatMessage[]>(api, 'GET', `/v1/chat/threads/${id(threadId)}/messages`, { query: { limit, before } });
export const sendText = (api: Api, threadId: string, text: string) =>
  call<ChatMessage>(api, 'POST', `/v1/chat/threads/${id(threadId)}/messages`, { body: { kind: 'text', text } });
export const sendPhoto = (api: Api, threadId: string, url: string) =>
  call<ChatMessage>(api, 'POST', `/v1/chat/threads/${id(threadId)}/messages`, { body: { kind: 'photo', url } });
export const markThreadRead = (api: Api, threadId: string) =>
  call(api, 'POST', `/v1/chat/threads/${id(threadId)}/read`);

// ---- public, config, telemetry ----
export const getBrand = (api: Api) => call<Json>(api, 'GET', '/v1/brand');
export const getConfig = (api: Api) => call<Json>(api, 'GET', '/v1/config');
export const listContent = (api: Api, kind: 'banner' | 'notice' | 'news' | 'tip' | 'faq' | 'legal') =>
  call<ContentItem[]>(api, 'GET', '/v1/content', { query: { kind } });
export const cancellationPolicy = (api: Api) => call<Json>(api, 'GET', '/v1/policy/cancellation');
/** Visible reviews, newest first (후기 전체 c26a): rating, body, masked name, service_code, created_at; 20 a page. */
export const publicReviews = (api: Api, cursor?: string | null) =>
  page<Json>(api, '/v1/public/reviews', { limit: 20, cursor });
export const publicProof = (api: Api) => call<Json>(api, 'GET', '/v1/public/proof');

/** Error report for the global handler and the error boundary; the caller ignores a failure of the report itself. */
export const reportClientError = (
  api: Api,
  // `app` is the surface the server knows: web, android, ios, console; `version` is required there.
  report: { message: string; stack?: string; app: string; version: string },
) => call(api, 'POST', '/v1/client-errors', { body: report });

export const uploadPhoto = (api: Api, file: UploadFile, name?: string) => upload(api, file, name);

// ---- customer app 3.1 (M6.2), each behind its own switch in GET /v1/features ----
/** The office's intake form inside the booking (switch app_intake): the link page's view; 404 while no live link is out. */
export const myBookingIntake = (api: Api, bookingId: string) =>
  call<Json>(api, 'GET', `/v1/bookings/${id(bookingId)}/intake`);
/** Saves it: the link page's body without the token (PIPA and contract consent included). */
export const submitMyBookingIntake = (api: Api, bookingId: string, body: Json) =>
  call<Json>(api, 'POST', `/v1/bookings/${id(bookingId)}/intake`, { body });
export type TimelineStep = {
  step: 'assigned' | 'on_the_way' | 'arrived' | 'started' | 'inspection' | 'done';
  at: string;
};
export type BookingTimeline = { steps: TimelineStep[]; photos: { before?: string[]; after?: string[] } | null };
/** The team's progress on an own booking and the photos shared at completion (switch booking_timeline). */
export const bookingTimeline = (api: Api, bookingId: string) =>
  call<BookingTimeline>(api, 'GET', `/v1/bookings/${id(bookingId)}/timeline`);
export type OldBooking = {
  number: string;
  old_number: string;
  source: string;
  service_code: string;
  visit_date: string;
  start_hour: number;
  status: number;
  road_address: string | null;
};
/** An imported booking by its old order number and the account's phone (switch alias_lookup); any miss is 404. */
export const lookupOldBooking = (api: Api, number: string, phone: string) =>
  call<OldBooking>(api, 'POST', '/v1/bookings/alias-lookup', { body: { number, phone } });

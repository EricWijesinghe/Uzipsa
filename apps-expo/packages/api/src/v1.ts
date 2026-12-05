// Shapes of the Version 1 contract (expo-port 01 §5.3, 02 §3/§6) that openapi.json does not describe yet.
// Money answers are checked with zod: a contract break shows as `bad_response`, never as a wrong amount.

import { z } from 'zod';

import { ApiError } from './errors';

export type Json = Record<string, unknown>;

const won = z.number().int().nonnegative();

/** Parses `body` with `schema`; anything else is `bad_response` with the answer's HTTP status. */
export function parseMoney<T>(schema: z.ZodType<T>, body: unknown, status = 200): T {
  const r = schema.safeParse(body);
  if (!r.success) throw new ApiError(status, 'bad_response');
  return r.data;
}

export interface Address {
  id: string;
  kind: string;
  label: string;
  road_address: string;
  detail: string;
  district_code: string;
  size_pyeong: number | null;
  household?: Json;
}

export type AddressInput = Omit<Address, 'id'>;

export interface Booking {
  id: string;
  number: string;
  service_code: string;
  status: number;
  unit_index?: number | null;
  unit_counts?: number[] | null;
  minutes?: number | null;
  /** Wished day until staff send a payment request, then the confirmed visit day. */
  visit_date: string;
  start_hour: number;
  address?: Json;
  /** Price shown when the customer asked (예상 금액). */
  estimate?: number | null;
  /** Price staff sent in the payment request, before the coupon. */
  final_price?: number | null;
  /** Amount due now: final_price minus the coupon discount, or the deposit share (deposit_mode percent). */
  deposit?: number | null;
  discount?: number | null;
  coupon_id?: string | null;
  paid_amount?: number | null;
  /** Pay deadline of an open payment request (owner setting `payment_request_hours` after the send). */
  pay_due_at?: string | null;
  list_price?: number | null;
  balance_paid?: boolean;
  answers?: Json | null;
  thread_id?: string | null;
  pro_id?: string | null;
  visit_notes?: Json;
  reviewed?: boolean;
  created_at: string;
  updated_at?: string;
  completed_at?: string | null;
  [extra: string]: unknown;
}

/** Fields of a booking every screen trusts for money and status. */
const bookingCore = {
  id: z.string().min(1),
  service_code: z.string(),
  status: z.number().int(),
  visit_date: z.string(),
  start_hour: z.number().int(),
  estimate: won.nullish(),
  final_price: won.nullish(),
  deposit: won.nullish(),
  discount: won.nullish(),
  paid_amount: won.nullish(),
  coupon_id: z.string().nullish(),
  pay_due_at: z.string().nullish(),
};

export const bookingSchema = z.looseObject(bookingCore) as unknown as z.ZodType<Booking>;

/**
 * Answer of `POST /bookings/{id}/coupon`: the booking with the coupon applied. The amount due is never more than the
 * sent price minus the discount (equal when it is paid in full; less with deposit_mode percent, where the coupon comes
 * off the 잔금 first), and the discount never more than the price.
 */
export const couponResultSchema = z
  .looseObject({ ...bookingCore, final_price: won, deposit: won, discount: won.nullish() })
  .refine((b) => b.deposit <= b.final_price - (b.discount ?? 0), 'deposit is over final_price - discount')
  .refine((b) => (b.discount ?? 0) <= b.final_price, 'discount over price') as unknown as z.ZodType<
  Booking & { final_price: number; deposit: number }
>;

/**
 * Answer of `POST /bookings/{id}/deposit` for a payment request a coupon covers in full: the booking, now confirmed
 * (status 1, or 2 with a team). Anything else means nothing was confirmed.
 */
export const depositResultSchema = z.looseObject({
  ...bookingCore,
  status: z.number().int().min(1),
}) as unknown as z.ZodType<Booking>;

/** Answer of `POST /bookings/price` (pay-now, read-only): the server's price for a draft and its coupon; `total` is due. */
export const bookingPriceSchema = z.looseObject({
  list_price: won,
  multi_discount: won,
  discount: won,
  total: won,
  welcome: z.boolean().nullish(),
});
export type BookingPrice = z.infer<typeof bookingPriceSchema>;

/** Answer of `GET /me/points`: the balance and the programme's cap per payment (basis points of the total). */
export const walletSchema = z.looseObject({ enabled: z.boolean(), balance: won, max_use_bps: won });
export type Wallet = z.infer<typeof walletSchema>;

/** Body of a `quote` chat message (the payment request card), written by the server. */
export const quoteBodySchema = z.looseObject({
  booking_id: z.string().min(1),
  final_price: won,
  deposit: won,
  estimate: won.nullish(),
  note: z.string().nullish(),
  service_code: z.string(),
  visit_date: z.string(),
  start_hour: z.number().int(),
  /** The request's deadline; a resent card keeps it. */
  pay_due_at: z.string().nullish(),
});
export type QuoteBody = z.infer<typeof quoteBodySchema>;

/** Reads a payment card's body; null when it is not a valid card (shown as unknown, never payable). */
export const parseQuoteBody = (body: unknown): QuoteBody | null => {
  const r = quoteBodySchema.safeParse(body);
  return r.success ? r.data : null;
};

/** Parameters for the server's hosted Toss page. Version 1 is Toss only: any other gateway is a contract break. */
export const checkoutIntentSchema = z
  .looseObject({
    id: z.string().min(1),
    amount: won,
    total: won,
    points: won,
    order_name: z.string(),
    method: z.string(),
    gateway: z.literal('tosspayments'),
    store_id: z.string().nullish(),
    // Empty from a DEV_MODE server: its dev gateway has no payment page and settles the checkout id itself.
    channel_key: z.string(),
  })
  .refine((c) => c.amount === c.total - c.points, 'amount is not total - points');
export type CheckoutIntent = z.infer<typeof checkoutIntentSchema>;

export const virtualAccountSchema = z.looseObject({
  bank: z.string().nullish(),
  account_number: z.string().nullish(),
  holder: z.string().nullish(),
  due: z.string().nullish(),
  amount: won,
});
export type VirtualAccount = z.infer<typeof virtualAccountSchema>;

export const checkoutResultSchema = z.looseObject({
  status: z.enum(['paid', 'awaiting_deposit']),
  booking_id: z.string().min(1),
  virtual_account: virtualAccountSchema.nullish(),
});
export type CheckoutResult = z.infer<typeof checkoutResultSchema>;

/** `GET /bookings/{id}/cancel-preview`: what cancelling now costs. The refund never exceeds what was paid. */
export const cancelPreviewSchema = z
  .looseObject({
    can_cancel: z.boolean(),
    days_before: z.number().int(),
    percent: z.number().int().nullish(),
    paid: won,
    fee: won,
    refund: won,
    reschedule_allowed: z.boolean().optional(),
  })
  .refine((p) => p.refund <= p.paid && p.fee <= p.paid, 'refund or fee over paid');
export type CancelPreview = z.infer<typeof cancelPreviewSchema>;

export interface ChatThread {
  id: string;
  topic: string;
  booking_id?: string | null;
  unread_member?: number;
  unread_staff?: number;
  last_message_at: string;
  last_message?: { kind: string; body: unknown } | null;
  /** Console inbox only. */
  customer_name?: string | null;
  customer_phone?: string | null;
  [extra: string]: unknown;
}

export interface ChatMessage {
  id: string;
  thread_id: string;
  sender: string;
  kind: 'text' | 'photo' | 'quote' | 'system' | 'card' | (string & {});
  body: unknown;
  created_at: string;
}

/** Push and WebSocket events (`{type, data}`). */
export type RealtimeEvent =
  | { type: 'chat.message'; data: { message: ChatMessage } }
  | {
      type: 'booking.status' | 'booking.cancelled' | 'booking.completed' | 'booking.reschedule_confirmed';
      data: { booking_id: string };
    }
  | { type: 'resync'; data?: undefined }
  | { type: string; data?: unknown };

export interface ContentItem {
  id: string;
  kind: string;
  link?: string | null;
  image_url?: string | null;
  title: Record<string, string> | string;
  body?: { text?: Record<string, string> | string; link?: unknown; card?: { label?: unknown; value?: unknown } };
  created_at?: string;
  active?: boolean;
  sort_order?: number;
}

export interface Me {
  name: string | null;
  phone: string;
  email?: string | null;
  logins?: string[];
  created_at: string;
}

export interface Consents {
  items: { kind: string; granted: boolean }[];
  version: string;
  reconsent_required: boolean;
}

export interface Slot {
  start_hour: number;
  available: boolean;
  seats_left?: number | null;
}

/** Console 상담함 / 예약 일정 detail: `GET /admin/bookings/{id}`. */
export interface AdminBookingDetail {
  booking: Booking;
  customer: { id?: string; name?: string | null; phone?: string | null } & Json;
  estimate_breakdown?: Json | null;
  payments?: Json[];
  [extra: string]: unknown;
}

/** Console badges: `GET /admin/dashboard`. */
export interface Dashboard {
  unread_threads: number;
  open_quotes?: number;
  today_jobs?: number;
  unassigned?: number;
  average_rating?: number | null;
  /** The screen signing in opens (운영 규칙): the home dashboard, or 상담함 as design v1.9 had it. */
  console_home?: 'dashboard' | 'inbox';
  /** `?view=home` only. */
  home?: DashboardHome;
  [extra: string]: unknown;
}

/** One period's figures; money (`revenue`, `refunds`) is null below admin rank. Dates are Seoul days. */
export interface HomePeriod {
  from: string;
  to: string;
  consults: number;
  converted: number;
  paid: number;
  coupons: number;
  customers: number;
  revenue: number | null;
  refunds: number | null;
}

export type HomePeriodKey = 'today' | 'yesterday' | 'week' | 'prev_week' | 'month' | 'prev_month';

export interface HomeVisit {
  id: string;
  number: string;
  visit_date: string;
  start_hour: number;
  service_code: string;
  status: number;
  team_name: string | null;
}

export interface HomeReview {
  booking_id: string;
  rating: number;
  body: string;
  service_code: string;
  created_at: string;
}

/** Admin only (null for consultants): Toss key mode, Solapi, the last backup and the server version. */
export interface HomeHealth {
  toss: 'live' | 'test' | null;
  sms_configured: boolean;
  sms_last_ok_at: string | null;
  sms_last_fail_at: string | null;
  sms_balance: number | null;
  sms_checked_at: string | null;
  backup_at: string | null;
  backup_ok: boolean | null;
  version: string;
}

/** The console home (`GET /admin/dashboard?view=home`), kept 30 s by the server. */
export interface DashboardHome {
  today: string;
  periods: Record<HomePeriodKey, HomePeriod>;
  /** The last 14 days, oldest first. */
  daily: { date: string; consults: number; paid: number; revenue: number | null }[];
  queue: {
    requested: number;
    requested_due_soon: number;
    refund_requests: number;
    /** The booking of the oldest pending refund request, opened from the queue. */
    refund_request_booking: string | null;
    dead_letters: number;
  };
  /** Paid visits of the next 7 days (today first), at most 100. */
  upcoming: HomeVisit[];
  reviews: HomeReview[];
  review_count: number;
  health: HomeHealth | null;
}

// Version 1 booking rules (consultation first, full payment), shared by the customer app and the console.
// The server owns every rule here; these functions only decide what to show between two server answers.
// Source: DODA 01_버전1_기획서 §1-6/§1-7, 06_개발_변경_내역 §6-2/§6-3.

import { addDays, daysBetween, isYmd, seoulDate, seoulHour } from './dates';

/** The four status names plus 취소. The server has no "payment requested" status: it is status 0 with a price. */
export type Stage = 'consult' | 'requested' | 'paid' | 'done' | 'cancelled';

export const STAGES: readonly Stage[] = ['consult', 'requested', 'paid', 'done', 'cancelled'];

/** Message key of each stage name (상담 중, 결제 요청, 결제 완료, 서비스 완료, 취소). */
export const STAGE_KEYS = {
  consult: 'v1StConsult',
  requested: 'v1StRequested',
  paid: 'v1StPaid',
  done: 'v1StDone',
  cancelled: 'v1StCancelled',
} as const satisfies Record<Stage, string>;

export interface StageInput {
  status: number;
  final_price?: number | null;
}

/** Stage from the server's status and final price. Status 2 (assigned, old data) counts as paid. */
export function v1Stage(b: StageInput): Stage {
  if (b.status < 0) return 'cancelled';
  if (b.status === 0) return b.final_price == null ? 'consult' : 'requested';
  return b.status >= 3 ? 'done' : 'paid';
}

/** Still open: not finished and not cancelled. */
export const isActive = (b: StageInput) => b.status >= 0 && b.status < 3;

/**
 * Default hours to pay after a payment request (server `payment_request_hours`, an owner setting). Display only: the
 * deadline itself always comes from the server (`pay_due_at` on the booking and on the payment card).
 */
export const PAY_REQUEST_HOURS = 48;
const HOUR_MS = 3_600_000;

/** The server's pay deadline, or null when it is missing or not a date. */
export function payDeadline(payDueAt: unknown): Date | null {
  if (typeof payDueAt !== 'string') return null;
  const t = Date.parse(payDueAt);
  return Number.isNaN(t) ? null : new Date(t);
}

/** Hours left until `payDueAt`, rounded up; 0 once it has passed. */
export const payHoursLeft = (payDueAt: Date, now: Date = new Date()) =>
  Math.max(0, Math.ceil((payDueAt.getTime() - now.getTime()) / HOUR_MS));

/** Open consultation requests a customer may hold at once (server max_open_quote_requests). */
export const MAX_OPEN_REQUESTS = 3;

/** Requests still waiting for a price or a payment (status 0). */
export const openRequests = (bookings: readonly StageInput[]) => bookings.filter((b) => b.status === 0).length;

/** False when a new request would be refused with `too_many_open_requests`. */
export const canOpenRequest = (bookings: readonly StageInput[]) => openRequests(bookings) < MAX_OPEN_REQUESTS;

/** Start hours staff may put in a payment request, inclusive: owner settings `visit_hour_start` / `visit_hour_end`. */
export interface VisitHours {
  start: number;
  end: number;
}
export const DEFAULT_VISIT_HOURS: VisitHours = { start: 7, end: 20 };

const isHour = (v: unknown): v is number => Number.isInteger(v) && (v as number) >= 0 && (v as number) <= 23;

/** The owner's visit hours from the `booking` object of GET /v1/config; the defaults when missing or not a range. */
export function visitHoursFrom(booking: unknown): VisitHours {
  const b = (booking ?? {}) as { visit_hour_start?: unknown; visit_hour_end?: unknown };
  const { visit_hour_start: start, visit_hour_end: end } = b;
  return isHour(start) && isHour(end) && start <= end ? { start, end } : DEFAULT_VISIT_HOURS;
}

export const visitHours = (r: VisitHours = DEFAULT_VISIT_HOURS): number[] =>
  Array.from({ length: r.end - r.start + 1 }, (_, i) => r.start + i);
export const isVisitHour = (h: number, r: VisitHours = DEFAULT_VISIT_HOURS) =>
  Number.isInteger(h) && h >= r.start && h <= r.end;

export interface DisplayInput extends StageInput {
  visit_date?: string | null;
  pro_id?: string | null;
  /** The server's pay deadline of an open payment request. */
  pay_due_at?: string | null;
}

/**
 * The stage to show now. The server's 60-second job closes a request whose wished day has passed with no price
 * (`request_expired`), cancels a payment request unpaid at its `pay_due_at` (`pay_request_expired`), and completes a
 * paid visit (no partner assigned) the day after it. Between that job and the next reload, the screen already shows
 * the outcome.
 */
export function displayStage(b: DisplayInput, now: Date = new Date()): Stage {
  const stage = v1Stage(b);
  const today = seoulDate(now);
  const past = !!b.visit_date && b.visit_date < today;
  if (stage === 'consult' && past) return 'cancelled';
  const due = payDeadline(b.pay_due_at);
  if (stage === 'requested' && due && due.getTime() <= now.getTime()) return 'cancelled';
  if (stage === 'paid' && past && !b.pro_id) return 'done';
  return stage;
}

/** Day the server closes an unpriced request: the day after the wished day. */
export const requestClosesOn = (wishedDate: string) => addDays(wishedDate, 1);

/** Day a paid visit turns 서비스 완료 by itself: the day after the visit. */
export const autoCompletesOn = (visitDate: string) => addDays(visitDate, 1);

/** Days until the visit: 0 on the day, negative after it. */
export const dDay = (visitDate: string, now: Date = new Date()) => daysBetween(seoulDate(now), visitDate);

// ---- chat: which payment card can still be paid ----

export interface ChatMessageLike {
  id: string;
  kind: string;
  body: unknown;
  created_at: string;
}

const CLOSING_CODES = new Set(['pay_request_expired', 'request_expired', 'booking_cancelled']);

const systemCode = (m: ChatMessageLike) => {
  if (m.kind !== 'system' || typeof m.body !== 'object' || m.body === null) return null;
  const b = m.body as { code?: unknown; params?: { status?: unknown } };
  if (b.code === 'status_changed' && b.params?.status === -1) return 'booking_cancelled';
  return typeof b.code === 'string' ? b.code : null;
};

export interface QuoteState {
  /** Only the newest payment card is payable: the server charges the booking's current amount. */
  latestQuoteId: string | null;
  paid: boolean;
  /** Cancelled or expired: cards stay readable without a pay button. */
  closed: boolean;
  /** Pay deadline of the newest card (server `pay_due_at`); null when the card has none. */
  deadline: Date | null;
}

/**
 * Reads a thread's messages (oldest first) for the state of its payment cards. A cancellation after the payment (a
 * refund) closes the card again. The deadline is the card's `pay_due_at` (a resent card keeps the first deadline).
 */
export function quoteState(messages: readonly ChatMessageLike[], now: Date = new Date()): QuoteState {
  const codes = messages.map(systemCode);
  const lastPaid = codes.lastIndexOf('deposit_paid');
  const closedAfter = codes.some((c, i) => i > lastPaid && c !== null && CLOSING_CODES.has(c));
  const paid = lastPaid >= 0 && !closedAfter;
  const latest = messages.filter((m) => m.kind === 'quote').at(-1) ?? null;
  const body = latest && typeof latest.body === 'object' && latest.body !== null ? latest.body : {};
  const deadline = payDeadline((body as { pay_due_at?: unknown }).pay_due_at);
  const expired = deadline !== null && deadline.getTime() <= now.getTime();
  const closed = closedAfter || (!paid && expired);
  return { latestQuoteId: latest?.id ?? null, paid, closed, deadline };
}

/** Whether the card `messageId` gets a pay button. */
export const quotePayable = (s: QuoteState, messageId: string) => s.latestQuoteId === messageId && !s.paid && !s.closed;

export interface BalanceState {
  /** The newest 잔금 request (system line `balance_due`, deposit_mode percent); only it can be paid. */
  latestId: string | null;
  paid: boolean;
  /** Cancelled after the request: the card stays readable without a pay button. */
  closed: boolean;
}

/** Reads a thread's messages (oldest first) for the state of its 잔금 card. */
export function balanceState(messages: readonly ChatMessageLike[]): BalanceState {
  const codes = messages.map(systemCode);
  const last = codes.lastIndexOf('balance_due');
  if (last < 0) return { latestId: null, paid: false, closed: false };
  const after = codes.slice(last + 1);
  return {
    latestId: messages[last]?.id ?? null,
    paid: after.includes('balance_paid'),
    closed: after.some((c) => c !== null && CLOSING_CODES.has(c)),
  };
}

// ---- console: the payment request form (결제 요청) ----

/** Latest visit date a payment request may name, counted from today. */
export const PAY_REQUEST_MAX_DAYS = 180;
export const PAY_REQUEST_NOTE_MAX = 300;

export interface PaymentRequestInput {
  final_price: number | null;
  visit_date: string;
  start_hour: number;
  note: string;
}

/**
 * Form start values: the wished date (never before today), the wished hour within the visit hours, the price sent or
 * estimated.
 */
export function paymentRequestDefaults(
  b: { visit_date?: string | null; start_hour?: number | null; final_price?: number | null; estimate?: number | null },
  now: Date = new Date(),
  hours: VisitHours = DEFAULT_VISIT_HOURS,
): PaymentRequestInput {
  const today = seoulDate(now);
  const wished = b.visit_date && isYmd(b.visit_date) && b.visit_date > today ? b.visit_date : today;
  const hour = Math.min(hours.end, Math.max(hours.start, b.start_hour ?? hours.start + 2));
  return { final_price: b.final_price ?? b.estimate ?? null, visit_date: wished, start_hour: hour, note: '' };
}

export type PaymentRequestField = 'final_price' | 'visit_date' | 'start_hour' | 'note';

/** Fields that would be refused, in form order; empty when the request can be sent. */
export function paymentRequestErrors(
  input: PaymentRequestInput,
  now: Date = new Date(),
  hours: VisitHours = DEFAULT_VISIT_HOURS,
): PaymentRequestField[] {
  const today = seoulDate(now);
  const errors: PaymentRequestField[] = [];
  const p = input.final_price;
  if (p === null || !Number.isSafeInteger(p) || p <= 0) errors.push('final_price');
  const d = input.visit_date;
  if (!isYmd(d) || d < today || d > addDays(today, PAY_REQUEST_MAX_DAYS)) errors.push('visit_date');
  // Today: only an hour still ahead in Seoul; a visit time that has already gone by cannot be paid for.
  if (!isVisitHour(input.start_hour, hours) || (d === today && input.start_hour <= seoulHour(now)))
    errors.push('start_hour');
  if (input.note.length > PAY_REQUEST_NOTE_MAX) errors.push('note');
  return errors;
}

/** Body of `POST /admin/bookings/{id}/send-quote`. `override` after an admin confirmed a price far from the estimate. */
export function sendQuoteBody(input: PaymentRequestInput, override = false) {
  const note = input.note.trim();
  return {
    final_price: input.final_price,
    quote_id: null,
    note: note === '' ? null : note,
    visit_date: input.visit_date,
    start_hour: input.start_hour,
    ...(override ? { override: true } : {}),
  };
}

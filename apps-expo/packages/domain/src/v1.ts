// Version 1 booking rules (consultation first, full payment), shared by the customer app and the console.
// The server owns every rule here; these functions only decide what to show between two server answers.
// Source: DODA 01_버전1_기획서 §1-6/§1-7, 06_개발_변경_내역 §6-2/§6-3.

import { addDays, daysBetween, isYmd, seoulDate } from './dates';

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

/** Hours the customer has to pay after a payment request (server PAY_REQUEST_HOURS). */
export const PAY_REQUEST_HOURS = 48;
const HOUR_MS = 3_600_000;

export const payDeadline = (sentAt: string | Date) =>
  new Date(new Date(sentAt).getTime() + PAY_REQUEST_HOURS * HOUR_MS);

/** Hours left to pay, rounded up; 0 once the deadline has passed. */
export const payHoursLeft = (sentAt: string | Date, now: Date = new Date()) =>
  Math.max(0, Math.ceil((payDeadline(sentAt).getTime() - now.getTime()) / HOUR_MS));

/** Open consultation requests a customer may hold at once (server max_open_quote_requests). */
export const MAX_OPEN_REQUESTS = 3;

/** Requests still waiting for a price or a payment (status 0). */
export const openRequests = (bookings: readonly StageInput[]) => bookings.filter((b) => b.status === 0).length;

/** False when a new request would be refused with `too_many_open_requests`. */
export const canOpenRequest = (bookings: readonly StageInput[]) => openRequests(bookings) < MAX_OPEN_REQUESTS;

/** Visit hours staff may put in a payment request: 7 to 20 o'clock. */
export const FIRST_VISIT_HOUR = 7;
export const LAST_VISIT_HOUR = 20;
export const VISIT_HOURS: readonly number[] = Array.from(
  { length: LAST_VISIT_HOUR - FIRST_VISIT_HOUR + 1 },
  (_, i) => FIRST_VISIT_HOUR + i,
);
export const isVisitHour = (h: number) => Number.isInteger(h) && h >= FIRST_VISIT_HOUR && h <= LAST_VISIT_HOUR;

export interface DisplayInput extends StageInput {
  visit_date?: string | null;
  pro_id?: string | null;
}

/**
 * The stage to show now. The server's 60-second job closes a request whose wished day has passed with no price
 * (`request_expired`), cancels a payment request unpaid after 48 hours (`pay_request_expired`), and completes a paid
 * visit (no partner assigned) the day after it. Between that job and the next reload, the screen already shows the
 * outcome. `quoteSentAt` is the newest payment request's time, when known.
 */
export function displayStage(b: DisplayInput, now: Date = new Date(), quoteSentAt?: string | Date | null): Stage {
  const stage = v1Stage(b);
  const today = seoulDate(now);
  const past = !!b.visit_date && b.visit_date < today;
  if (stage === 'consult' && past) return 'cancelled';
  if (stage === 'requested' && quoteSentAt && payHoursLeft(quoteSentAt, now) === 0) return 'cancelled';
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
  /** Pay deadline of the newest card. */
  deadline: Date | null;
}

/** Reads a thread's messages (oldest first) for the state of its payment cards. */
export function quoteState(messages: readonly ChatMessageLike[], now: Date = new Date()): QuoteState {
  const codes = messages.map(systemCode);
  const paid = codes.includes('deposit_paid');
  const latest = messages.filter((m) => m.kind === 'quote').at(-1) ?? null;
  const deadline = latest ? payDeadline(latest.created_at) : null;
  const expired = deadline !== null && deadline.getTime() <= now.getTime();
  const closed = !paid && (codes.some((c) => c !== null && CLOSING_CODES.has(c)) || expired);
  return { latestQuoteId: latest?.id ?? null, paid, closed, deadline };
}

/** Whether the card `messageId` gets a pay button. */
export const quotePayable = (s: QuoteState, messageId: string) => s.latestQuoteId === messageId && !s.paid && !s.closed;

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

/** Form start values: the wished date (never before today), the wished hour within 7–20, the price sent or estimated. */
export function paymentRequestDefaults(
  b: { visit_date?: string | null; start_hour?: number | null; final_price?: number | null; estimate?: number | null },
  now: Date = new Date(),
): PaymentRequestInput {
  const today = seoulDate(now);
  const wished = b.visit_date && isYmd(b.visit_date) && b.visit_date > today ? b.visit_date : today;
  const hour = Math.min(LAST_VISIT_HOUR, Math.max(FIRST_VISIT_HOUR, b.start_hour ?? FIRST_VISIT_HOUR + 2));
  return { final_price: b.final_price ?? b.estimate ?? null, visit_date: wished, start_hour: hour, note: '' };
}

export type PaymentRequestField = 'final_price' | 'visit_date' | 'start_hour' | 'note';

/** Fields that would be refused, in form order; empty when the request can be sent. */
export function paymentRequestErrors(input: PaymentRequestInput, now: Date = new Date()): PaymentRequestField[] {
  const today = seoulDate(now);
  const errors: PaymentRequestField[] = [];
  const p = input.final_price;
  if (p === null || !Number.isSafeInteger(p) || p <= 0) errors.push('final_price');
  const d = input.visit_date;
  if (!isYmd(d) || d < today || d > addDays(today, PAY_REQUEST_MAX_DAYS)) errors.push('visit_date');
  if (!isVisitHour(input.start_hour)) errors.push('start_hour');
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

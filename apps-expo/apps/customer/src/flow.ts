// Customer-side rules between two server answers: which screen comes next, what a booking's date line says.

import type { Address, Booking, ChatThread } from '@uzipsa/api';
import { addDays, hourLabel, seoulDate, v1Stage, visitLabel, type DateLang, type Service } from '@uzipsa/domain';
import type { Lang, MessageKey, T } from '@uzipsa/i18n';

/** Wished days start tomorrow and reach 60 days out (server `date_out_of_range` otherwise). */
export const MAX_DAYS_AHEAD = 60;
export const firstWishDay = (now: Date = new Date()) => addDays(seoulDate(now), 1);
export const lastWishDay = (now: Date = new Date()) => addDays(firstWishDay(now), MAX_DAYS_AHEAD - 1);

/** A studio-size service takes homes up to its `max_pyeong`; an address without a size is asked in the consultation. */
export const fitsService = (a: Pick<Address, 'size_pyeong'>, s: Pick<Service, 'max_pyeong'>) =>
  s.max_pyeong == null || (a.size_pyeong != null && a.size_pyeong <= s.max_pyeong);

/** Services that ask questions before the address: their detail's 예상 금액 알아보기 opens the questions (c07m1). */
export function serviceRoute(s: Service): string | null {
  const asks = s.code === 'move_in' || s.code === 'move_out' || s.code === 'whole_home' || s.pricing.type === 'quote';
  return asks ? `/quote/${s.code}` : null;
}

/** After sign-in: exactly one saved address that fits skips the address step. */
export function addressStep(
  addresses: readonly Address[],
  s: Service,
): { next: 'schedule'; addressId: string } | { next: 'address' } {
  const only = addresses.length === 1 ? addresses[0] : undefined;
  return only && fitsService(only, s) ? { next: 'schedule', addressId: only.id } : { next: 'address' };
}

/** Tools a customer lays out before a service that needs them (c10 준비물 안내, c13 준비물 체크). */
export const PREP_TOOLS: readonly MessageKey[] = [
  'tool_vacuum',
  'tool_trash',
  'tool_mop',
  'tool_cloth',
  'tool_gloves',
  'tool_sponge',
  'tool_spray',
];

/** The wished hour as a one-hour window: "오전 8시~9시", "오전 11시~오후 12시" / "8 AM–9 AM". */
export function hourWindow(hour: number, lang: Lang): string {
  const start = hourLabel(hour, lang);
  const end = hourLabel((hour + 1) % 24, lang);
  if (lang !== 'ko') return `${start}–${end}`;
  const samePeriod = hour + 1 !== 12 && hour + 1 !== 24;
  return `${start}~${samePeriod ? end.replace(/^\S+ /, '') : end}`;
}

/** Request tracker (3 steps): requested, confirmed by payment, done. */
export const requestStep = (status: number) => (status <= 0 ? 0 : status >= 3 ? 2 : 1);

/** Status 0 (any price) opens the request tracker; everything else the booking detail. */
export const bookingPath = (b: Pick<Booking, 'id' | 'status'>) =>
  b.status === 0 ? `/request/${b.id}` : `/booking/${b.id}`;

/** "희망 11월 27일 (금) 오전 9시" until staff set the visit in a payment request, then the date alone. */
export function whenLabel(
  b: Pick<Booking, 'status' | 'final_price' | 'visit_date' | 'start_hour'>,
  t: T,
  lang: Lang,
): string {
  const when = visitLabel(b.visit_date, b.start_hour, lang);
  return v1Stage(b) === 'consult' ? `${t('bkWished')} ${when}` : when;
}

/** Calendar counts for 내 예약: paid bookings only (open item 7-4), by visit day. */
export function paidDays(bookings: readonly Pick<Booking, 'status' | 'visit_date'>[]): Record<string, number> {
  const out: Record<string, number> = {};
  for (const b of bookings) if (b.status >= 1 && b.status < 3) out[b.visit_date] = (out[b.visit_date] ?? 0) + 1;
  return out;
}

const QUOTE_TOPICS = new Set(['move_in', 'move_out']);

/** "{service} 상담" for quote services, "{service} 문의" for others, 일반 문의, or the topic staff typed. */
export function threadTitle(topic: string, t: T, service: (code: string) => string): string {
  if (topic === 'other') return t('chatGeneral');
  const name = service(topic);
  if (name === topic) return topic;
  return QUOTE_TOPICS.has(topic) ? t('chatThreadConsult', { service: name }) : t('chatThreadAsk', { service: name });
}

/** One line under a thread title: the last message. */
export function threadPreview(
  last: ChatThread['last_message'],
  t: T,
  system: (code: string, params?: Record<string, unknown>) => string,
): string {
  if (!last) return '';
  const body = (typeof last.body === 'object' && last.body !== null ? last.body : {}) as Record<string, unknown>;
  switch (last.kind) {
    case 'text':
      return typeof body.text === 'string' ? body.text : '';
    case 'photo':
      return t('chatPhoto');
    case 'quote':
      return t('quoteArrived');
    case 'system':
      return system(String(body.code ?? ''), (body.params as Record<string, unknown> | undefined) ?? {});
    default:
      return '';
  }
}

/** Thread time: today the clock, yesterday 어제, older "12월 4일" / "Dec 4" (Korea time), as every other screen. */
export function threadTime(
  at: string,
  t: T,
  clock: (at: string) => string,
  now: Date = new Date(),
  lang: DateLang = 'ko',
): string {
  const day = seoulDate(new Date(at));
  const today = seoulDate(now);
  if (day === today) return clock(at);
  if (day === addDays(today, -1)) return t('chatYesterday');
  return monthDay(day, lang);
}

const METHOD_KEYS: Record<string, MessageKey> = {
  card: 'apMethodCard',
  kakaopay: 'apMethodKakao',
  naverpay: 'apMethodNaver',
  tosspay: 'apMethodToss',
  payco: 'apMethodPayco',
  samsungpay: 'apMethodSamsung',
  applepay: 'apMethodApple',
  transfer: 'apMethodTransfer',
  virtual_account: 'apMethodVirtual',
  phone: 'apMethodPhone',
};

/** Label of a Toss checkout method; a code this build does not know shows as it is. */
export const methodLabel = (code: string, t: T) => {
  const key = METHOD_KEYS[code];
  return key ? t(key) : code;
};

/** "도로명 주소 상세" from the address copy a booking carries. */
export function addressLine(b: Pick<Booking, 'address'>): string {
  const a = (b.address ?? {}) as { road_address?: unknown; detail?: unknown };
  return [a.road_address, a.detail].filter((v): v is string => typeof v === 'string' && v !== '').join(' ');
}

/** "오전 9시~11시" / "9 AM–11 AM": the visit hours (start plus the booked minutes, at least an hour), the second half-day word dropped when it repeats. */
export function hourRange(start: number, minutes: number | null | undefined, lang: DateLang): string {
  const end = start + Math.max(1, Math.ceil((minutes ?? 60) / 60));
  const from = hourLabel(start, lang);
  const to = hourLabel(end, lang);
  if (lang === 'en') return `${from}–${to}`;
  const half = from.split(' ')[0] ?? '';
  return `${from}~${to.startsWith(`${half} `) ? to.slice(half.length + 1) : to}`;
}

/** "11월 26일 오후 12:42" / "Nov 26, 12:42 PM": a moment in Korea time (progress steps, notices, coupons). */
export const momentLabel = (iso: string, lang: DateLang) =>
  new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', {
    month: lang === 'ko' ? 'long' : 'short',
    day: 'numeric',
    hour: 'numeric',
    minute: '2-digit',
    timeZone: 'Asia/Seoul',
  }).format(Date.parse(iso));

/** "2026년 9월 13일" / "Sep 13, 2026": a day with its year (joined, receipts). */
export const fullDate = (ymd: string, lang: DateLang) =>
  new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', {
    year: 'numeric',
    month: lang === 'ko' ? 'long' : 'short',
    day: 'numeric',
    timeZone: 'UTC',
  }).format(Date.parse(`${ymd}T00:00:00Z`));

/** "11월 28일" / "Nov 28": a day without the weekday (steps, reviews, coupon ends). */
export const monthDay = (ymd: string, lang: DateLang) =>
  new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', {
    month: lang === 'ko' ? 'long' : 'short',
    day: 'numeric',
    timeZone: 'UTC',
  }).format(Date.parse(`${ymd}T00:00:00Z`));

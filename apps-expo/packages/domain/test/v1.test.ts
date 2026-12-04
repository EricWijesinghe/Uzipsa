import { describe, expect, it } from '@jest/globals';
import {
  addDays,
  autoCompletesOn,
  balanceState,
  canOpenRequest,
  consultBody,
  couponDiscount,
  couponsFor,
  couponUsable,
  dateLabel,
  daysBetween,
  dDay,
  displayStage,
  hourLabel,
  visitLabel,
  isActive,
  isVisitHour,
  isYmd,
  monthGrid,
  openRequests,
  payDeadline,
  payHoursLeft,
  paymentRequestDefaults,
  paymentRequestErrors,
  quotePayable,
  quoteState,
  requestClosesOn,
  sendQuoteBody,
  seoulDate,
  shiftMonth,
  STAGE_KEYS,
  timeLabel,
  v1Stage,
  visitHours,
  visitHoursFrom,
  DEFAULT_VISIT_HOURS,
  type ChatMessageLike,
  type Coupon,
} from '../src';

// 2026-11-26 10:00 in Korea.
const NOW = new Date('2026-11-26T01:00:00Z');

describe('dates (Korea time)', () => {
  it('takes the Korean calendar day, not the UTC one', () => {
    expect(seoulDate(new Date('2026-11-26T14:59:59Z'))).toBe('2026-11-26');
    expect(seoulDate(new Date('2026-11-26T15:00:00Z'))).toBe('2026-11-27');
  });
  it('adds days across months and years and counts days between', () => {
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
    expect(addDays('2026-03-01', -1)).toBe('2026-02-28');
    expect(daysBetween('2026-11-26', '2026-12-01')).toBe(5);
    expect(daysBetween('2026-12-01', '2026-11-26')).toBe(-5);
  });
  it('accepts real days only', () => {
    expect(isYmd('2026-02-28')).toBe(true);
    expect(isYmd('2026-02-30')).toBe(false);
    expect(isYmd('2026-2-3')).toBe(false);
  });
  it('lays a month out in Sunday-first weeks', () => {
    const nov = monthGrid(2026, 11); // 1 Nov 2026 is a Sunday
    expect(nov[0]?.[0]).toBe('2026-11-01');
    expect(nov.every((w) => w.length === 7)).toBe(true);
    expect(nov.flat().filter(Boolean)).toHaveLength(30);
    const feb = monthGrid(2027, 2); // 1 Feb 2027 is a Monday
    expect(feb[0]?.slice(0, 2)).toEqual([null, '2027-02-01']);
    expect(feb.at(-1)?.at(-1)).toBeNull();
  });
  it('moves between months', () => {
    expect(shiftMonth(2026, 12, 1)).toEqual({ year: 2027, month: 1 });
    expect(shiftMonth(2026, 1, -1)).toEqual({ year: 2025, month: 12 });
  });
  it('labels days, hours and times per language', () => {
    expect(dateLabel('2026-11-27', 'ko')).toBe('11월 27일 (금)');
    expect(dateLabel('2026-11-27', 'en')).toBe('Fri, Nov 27');
    expect(hourLabel(14, 'ko')).toBe('오후 2시');
    expect(hourLabel(9, 'en')).toBe('9 AM');
    expect(visitLabel('2026-11-27', 14, 'ko')).toBe('11월 27일 (금) 오후 2시');
    expect(visitLabel('2026-11-27', 14, 'en')).toBe('Fri, Nov 27, 2 PM');
    expect(timeLabel('2026-11-26T05:05:00Z', 'ko')).toBe('오후 2:05');
  });
});

describe('v1Stage', () => {
  it('derives the five names from status and final price', () => {
    expect(v1Stage({ status: 0, final_price: null })).toBe('consult');
    expect(v1Stage({ status: 0 })).toBe('consult');
    expect(v1Stage({ status: 0, final_price: 80_000 })).toBe('requested');
    expect(v1Stage({ status: 1, final_price: 80_000 })).toBe('paid');
    expect(v1Stage({ status: 2 })).toBe('paid');
    expect(v1Stage({ status: 3 })).toBe('done');
    expect(v1Stage({ status: -1, final_price: 1 })).toBe('cancelled');
    expect(STAGE_KEYS.requested).toBe('v1StRequested');
  });
  it('counts open bookings and caps open requests at three', () => {
    const open = [{ status: 0 }, { status: 0, final_price: 1 }];
    expect(isActive({ status: 2 })).toBe(true);
    expect(isActive({ status: 3 })).toBe(false);
    expect(openRequests([...open, { status: 1 }, { status: -1 }])).toBe(2);
    expect(canOpenRequest(open)).toBe(true);
    expect(canOpenRequest([...open, { status: 0 }])).toBe(false);
  });
  it('allows visit hours 7 to 20 by default', () => {
    const hours = visitHours();
    expect(hours[0]).toBe(7);
    expect(hours.at(-1)).toBe(20);
    expect(hours).toHaveLength(14);
    expect([6, 7, 20, 21, 7.5].map((h) => isVisitHour(h))).toEqual([false, true, true, false, false]);
  });
  it("follows the owner's visit hours from the config answer", () => {
    const owner = visitHoursFrom({ visit_hour_start: 8, visit_hour_end: 18, payment_request_hours: 24 });
    expect(owner).toEqual({ start: 8, end: 18 });
    expect(visitHours(owner)).toEqual([8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18]);
    expect([7, 8, 18, 19].map((h) => isVisitHour(h, owner))).toEqual([false, true, true, false]);
    for (const bad of [undefined, null, {}, { visit_hour_start: 9 }, { visit_hour_start: 19, visit_hour_end: 8 }]) {
      expect(visitHoursFrom(bad)).toEqual(DEFAULT_VISIT_HOURS);
    }
    expect(visitHoursFrom({ visit_hour_start: -1, visit_hour_end: 24 })).toEqual(DEFAULT_VISIT_HOURS);
    expect(visitHoursFrom({ visit_hour_start: '8', visit_hour_end: 18 })).toEqual(DEFAULT_VISIT_HOURS);
  });
});

describe('pay deadline from the server and automatic changes', () => {
  it('reads the server deadline and counts hours left', () => {
    expect(payDeadline('2026-11-27T01:00:00Z')?.toISOString()).toBe('2026-11-27T01:00:00.000Z');
    expect(payDeadline(undefined)).toBeNull();
    expect(payDeadline('not a date')).toBeNull();
    expect(payHoursLeft(new Date('2026-11-27T01:00:00Z'), NOW)).toBe(24);
    expect(payHoursLeft(new Date('2026-11-26T00:30:00Z'), NOW)).toBe(0);
  });
  it('shows what the server job will do before the next reload', () => {
    expect(displayStage({ status: 0, visit_date: '2026-11-25' }, NOW)).toBe('cancelled');
    expect(displayStage({ status: 0, visit_date: '2026-11-26' }, NOW)).toBe('consult');
    const requested = { status: 0, final_price: 9, visit_date: '2026-11-30' };
    expect(displayStage({ ...requested, pay_due_at: '2026-11-26T00:59:00Z' }, NOW)).toBe('cancelled');
    expect(displayStage({ ...requested, pay_due_at: '2026-11-26T02:00:00Z' }, NOW)).toBe('requested');
    expect(displayStage(requested, NOW)).toBe('requested');
    expect(displayStage({ status: 1, visit_date: '2026-11-25' }, NOW)).toBe('done');
    expect(displayStage({ status: 1, visit_date: '2026-11-25', pro_id: 'p' }, NOW)).toBe('paid');
    expect(displayStage({ status: 1, visit_date: '2026-11-26' }, NOW)).toBe('paid');
    expect(displayStage({ status: 3 }, NOW)).toBe('done');
  });
  it('names the days of the automatic changes and the D-day', () => {
    expect(requestClosesOn('2026-11-30')).toBe('2026-12-01');
    expect(autoCompletesOn('2026-11-30')).toBe('2026-12-01');
    expect(dDay('2026-11-28', NOW)).toBe(2);
    expect(dDay('2026-11-26', NOW)).toBe(0);
  });
});

describe('quoteState', () => {
  const msg = (id: string, kind: string, body: unknown, created_at = '2026-11-25T02:00:00Z'): ChatMessageLike => ({
    id,
    kind,
    body,
    created_at,
  });
  const q1 = msg('q1', 'quote', { final_price: 80_000, pay_due_at: '2026-11-27T00:00:00Z' }, '2026-11-25T00:00:00Z');
  const q2 = msg('q2', 'quote', { final_price: 70_000, pay_due_at: '2026-11-27T03:00:00Z' }, '2026-11-25T03:00:00Z');

  it('makes only the newest card payable', () => {
    const s = quoteState([q1, msg('t', 'text', { text: 'hi' }), q2], NOW);
    expect(s.latestQuoteId).toBe('q2');
    expect(quotePayable(s, 'q2')).toBe(true);
    expect(quotePayable(s, 'q1')).toBe(false);
    expect(s.deadline?.toISOString()).toBe('2026-11-27T03:00:00.000Z');
  });
  it('closes cards after payment, cancellation or expiry', () => {
    expect(quoteState([q2, msg('s', 'system', { code: 'deposit_paid', params: { amount: 1 } })], NOW).paid).toBe(true);
    for (const code of ['pay_request_expired', 'request_expired', 'booking_cancelled']) {
      expect(quoteState([q2, msg('s', 'system', { code })], NOW).closed).toBe(true);
    }
    expect(quoteState([q2, msg('s', 'system', { code: 'status_changed', params: { status: -1 } })], NOW).closed).toBe(
      true,
    );
    expect(quoteState([q2, msg('s', 'system', { code: 'status_changed', params: { status: 1 } })], NOW).closed).toBe(
      false,
    );
    expect(quoteState([q2], new Date('2026-11-27T03:00:00Z')).closed).toBe(true);
  });
  it('keeps the first deadline on a resent card, whatever its send time', () => {
    const resent = msg('q3', 'quote', q2.body, '2026-11-27T02:00:00Z');
    const s = quoteState([q2, resent], new Date('2026-11-27T03:30:00Z'));
    expect(s.latestQuoteId).toBe('q3');
    expect(s.deadline?.toISOString()).toBe('2026-11-27T03:00:00.000Z');
    expect(quotePayable(s, 'q3')).toBe(false);
    expect(quoteState([msg('q4', 'quote', { final_price: 1 })], NOW)).toMatchObject({ deadline: null, closed: false });
  });
  it('reads the 잔금 card: open after the request, paid after balance_paid, closed after a cancel', () => {
    const due = (id: string) =>
      msg(id, 'system', { code: 'balance_due', params: { amount: 270_000, booking_id: 'b1' } });
    expect(balanceState([q2])).toEqual({ latestId: null, paid: false, closed: false });
    expect(balanceState([q2, due('d1')])).toEqual({ latestId: 'd1', paid: false, closed: false });
    const paid = msg('bp', 'system', { code: 'balance_paid', params: { amount: 270_000 } });
    expect(balanceState([q2, due('d1'), paid])).toEqual({ latestId: 'd1', paid: true, closed: false });
    expect(balanceState([due('d1'), msg('c', 'system', { code: 'booking_cancelled' })])).toMatchObject({
      closed: true,
    });
    expect(balanceState([due('d1'), paid, due('d2')])).toEqual({ latestId: 'd2', paid: false, closed: false });
  });
  it('shows a paid card as cancelled once the booking is cancelled and refunded', () => {
    const paid = msg('p', 'system', { code: 'deposit_paid', params: { amount: 1 } });
    const cancelled = quoteState([q2, paid, msg('c', 'system', { code: 'booking_cancelled' })], NOW);
    expect(cancelled).toMatchObject({ paid: false, closed: true });
    const viaStatus = quoteState(
      [q2, paid, msg('c', 'system', { code: 'status_changed', params: { status: -1 } })],
      NOW,
    );
    expect(viaStatus).toMatchObject({ paid: false, closed: true });
    // An expiry line before the payment of a later request does not close the paid card.
    const old = msg('x', 'system', { code: 'pay_request_expired' });
    expect(quoteState([old, q2, paid], new Date('2026-11-28T00:00:00Z'))).toMatchObject({ paid: true, closed: false });
  });
  it('is empty without cards and ignores malformed system bodies', () => {
    const s = quoteState([msg('s', 'system', null), msg('t', 'system', { code: 5 })], NOW);
    expect(s).toEqual({ latestQuoteId: null, paid: false, closed: false, deadline: null });
  });
});

describe('payment request form', () => {
  it('starts at the wished date and hour, never in the past or outside 7–20', () => {
    expect(paymentRequestDefaults({ visit_date: '2026-11-29', start_hour: 10, estimate: 50_000 }, NOW)).toEqual({
      final_price: 50_000,
      visit_date: '2026-11-29',
      start_hour: 10,
      note: '',
    });
    const past = paymentRequestDefaults({ visit_date: '2026-11-20', start_hour: 22, final_price: 60_000 }, NOW);
    expect(past).toMatchObject({ visit_date: '2026-11-26', start_hour: 20, final_price: 60_000 });
    expect(paymentRequestDefaults({ start_hour: 5 }, NOW)).toMatchObject({ start_hour: 7, final_price: null });
    expect(paymentRequestDefaults({}, NOW).start_hour).toBe(9);
  });
  it('flags each field the server would refuse', () => {
    const ok = { final_price: 80_000, visit_date: '2026-11-27', start_hour: 7, note: '' };
    expect(paymentRequestErrors(ok, NOW)).toEqual([]);
    expect(paymentRequestErrors({ ...ok, visit_date: '2027-05-25' }, NOW)).toEqual([]);
    expect(
      paymentRequestErrors({ final_price: 0, visit_date: '2026-11-25', start_hour: 21, note: 'x'.repeat(301) }, NOW),
    ).toEqual(['final_price', 'visit_date', 'start_hour', 'note']);
    expect(paymentRequestErrors({ ...ok, final_price: null, visit_date: '2027-05-26' }, NOW)).toEqual([
      'final_price',
      'visit_date',
    ]);
    expect(paymentRequestErrors({ ...ok, final_price: 1.5 }, NOW)).toEqual(['final_price']);
  });
  it("starts and checks the hour within the owner's visit hours", () => {
    const owner = { start: 8, end: 18 };
    expect(paymentRequestDefaults({ start_hour: 7 }, NOW, owner).start_hour).toBe(8);
    expect(paymentRequestDefaults({ start_hour: 20 }, NOW, owner).start_hour).toBe(18);
    expect(paymentRequestDefaults({}, NOW, owner).start_hour).toBe(10);
    const ok = { final_price: 80_000, visit_date: '2026-11-27', start_hour: 8, note: '' };
    expect(paymentRequestErrors(ok, NOW, owner)).toEqual([]);
    expect(paymentRequestErrors({ ...ok, start_hour: 7 }, NOW, owner)).toEqual(['start_hour']);
    expect(paymentRequestErrors({ ...ok, start_hour: 19 }, NOW, owner)).toEqual(['start_hour']);
  });
  it('refuses a visit hour already gone by today in Seoul', () => {
    const today = { final_price: 80_000, visit_date: '2026-11-26', start_hour: 11, note: '' };
    expect(paymentRequestErrors(today, NOW)).toEqual([]);
    expect(paymentRequestErrors({ ...today, start_hour: 10 }, NOW)).toEqual(['start_hour']);
    expect(paymentRequestErrors({ ...today, start_hour: 7 }, NOW)).toEqual(['start_hour']);
    expect(paymentRequestErrors({ ...today, visit_date: '2026-11-27', start_hour: 7 }, NOW)).toEqual([]);
  });
  it('builds the send-quote body', () => {
    const input = { final_price: 80_000, visit_date: '2026-11-28', start_hour: 9, note: '  ' };
    expect(sendQuoteBody(input)).toEqual({
      final_price: 80_000,
      quote_id: null,
      note: null,
      visit_date: '2026-11-28',
      start_hour: 9,
    });
    expect(sendQuoteBody({ ...input, note: ' 주차 가능 ' }, true)).toMatchObject({ note: '주차 가능', override: true });
  });
});

describe('consult request and coupons', () => {
  it('always asks for a consultation, with no payment method or coupon', () => {
    const body = consultBody({
      service_code: 'sofa',
      counts: [1, 2],
      address_id: 'a',
      visit_date: '2026-12-01',
      start_hour: 10,
    });
    expect(body).toEqual({
      service_code: 'sofa',
      unit_index: null,
      counts: [1, 2],
      address_id: 'a',
      visit_date: '2026-12-01',
      start_hour: 10,
      coupon_id: null,
      consult: true,
    });
    expect(body).not.toHaveProperty('payment_method_id');
    const quote = consultBody({
      service_code: 'move_in',
      address_id: 'a',
      visit_date: 'd',
      start_hour: 9,
      answers: { a: 1 },
    });
    expect(quote).toMatchObject({ answers: { a: 1 } });
    expect(quote).not.toHaveProperty('counts');
  });
  const coupon = (id: string, amount: number, extra: Partial<Coupon> = {}): Coupon => ({
    id,
    name: id,
    amount,
    expires_at: '2026-12-31T00:00:00Z',
    ...extra,
  });
  it('lists usable coupons for the service, largest first, plus the one this booking holds', () => {
    const list = [
      coupon('small', 3_000),
      coupon('big', 10_000),
      coupon('other', 20_000, { service_code: 'aircon' }),
      coupon('mine', 5_000, { service_code: 'sofa' }),
      coupon('used', 9_000, { used_booking_id: 'b2' }),
      coupon('held', 7_000, { used_booking_id: 'b1' }),
      coupon('old', 50_000, { expires_at: '2026-11-01T00:00:00Z' }),
    ];
    expect(couponsFor(list, { serviceCode: 'sofa', bookingId: 'b1', now: NOW }).map((c) => c.id)).toEqual([
      'big',
      'held',
      'mine',
      'small',
    ]);
    expect(couponUsable(coupon('x', 1), NOW)).toBe(true);
  });
  it('never takes off more than the price', () => {
    expect(couponDiscount(10_000, 80_000)).toBe(10_000);
    expect(couponDiscount(10_000, 6_000)).toBe(6_000);
    expect(couponDiscount(10_000, -1)).toBe(0);
  });
});

import { describe, expect, it, jest } from '@jest/globals';

import { ApiError, type Booking } from '@uzipsa/api';
import { addDays, seoulDate } from '@uzipsa/domain';
import { i18next, initI18n, labels, type T } from '@uzipsa/i18n';

import { firstRunError } from '../app/first-run';
import { pickFile, saveBlob } from '../src/files';
import { auditStamp, devLocked, localized, str, toInt } from '../src/kit';
import { PASSWORD_MIN, transferConfirmed, transferTargets } from '../src/screens/account';
import { actionLabel, actorName, periodQuery } from '../src/screens/audit';
import {
  awaitsTransfer,
  bookingActions,
  daysBefore,
  paymentLine,
  policyRefund,
  refundable,
  refundInput,
} from '../src/screens/booking-detail';
import { contentBody, contentDraft } from '../src/screens/content';
import { customerSubtitle } from '../src/screens/customers';
import { manualRefundBody, officeActions } from '../src/screens/office-money';
import { canApprove, crewPros, payeeAccountBody, payeeBy } from '../src/screens/payout-accounts';
import { menuRows, opensCommand } from '../src/screens/command';
import {
  customerLine,
  previewText,
  requestLine as payRequestLine,
  sendsOnEnter,
  topicIcon,
  topicTitle,
} from '../src/screens/inbox';
import { couponBody, parsePhones } from '../src/screens/marketing';
import { shownText } from '../src/screens/notify';
import { alertsBody, checkValue } from '../src/screens/ops';
import { factLines, overrideRatio, payWithinHours } from '../src/screens/payment-request';
import {
  bpsToPct,
  capacityBody,
  durationText,
  estimateText,
  newServiceBody,
  newServiceCode,
  pricingType,
  pctToBps,
  policyBody,
  policyTexts,
  priceTexts,
  pricingFrom,
  RULE_FIELDS,
  ruleBody,
  ruleTexts,
  serviceBody,
} from '../src/screens/pricing';
import { groupBody, groupDraft, groupProblem, toggleIn } from '../src/screens/pricing-groups';
import { bandBody, bandText, formulaBody, peakBody, tierPercent, withTier } from '../src/screens/pricing-more';
import { phoneMatches, requestLine } from '../src/screens/privacy';
import { devOnlyKey, ruleChanges, ruleLabel, ruleLabelKey, viewerItems, type RuleItem } from '../src/screens/rules';
import {
  areaOf,
  byDay,
  dayHeader,
  matchesStage,
  NO_FILTERS,
  paidCounts,
  rowFacts,
  rowTitle,
  scheduleQuery,
  shortService,
} from '../src/screens/schedule';
import {
  brandTextHard,
  businessBody,
  businessForm,
  fillLabelHard,
  enabledAfter,
  integrationBody,
  isHexColor,
  tossFormatError,
} from '../src/screens/settings';
import { inviteBody, staffActionsOpen, staffLine } from '../src/screens/staff';

initI18n('ko');
const t: T = (key, params) => i18next.t(key, params ?? {});
const l = { t, ...labels(t, 'ko') };
// Helpers that also format dates take the language with the labels.
const kl = { ...l, lang: 'ko' as const };

const booking = (patch: Partial<Booking>): Booking => ({
  id: 'b1',
  number: 'U-1',
  service_code: 'kitchen',
  status: 0,
  visit_date: '2026-12-01',
  start_hour: 9,
  created_at: '2026-11-20T00:00:00Z',
  ...patch,
});

describe('kit', () => {
  it('reads whole numbers, localized text and plain strings', () => {
    expect(toInt(' 1,200 ')).toBe(1200);
    expect(toInt('-3')).toBe(-3);
    expect(toInt('1.5')).toBeNull();
    expect(toInt('')).toBeNull();
    expect(localized({ ko: '공지', en: 'Notice' }, 'en')).toBe('Notice');
    expect(localized({ en: 'Only' }, 'ko')).toBe('Only');
    expect(localized('plain', 'ko')).toBe('plain');
    expect(localized(null, 'ko')).toBe('');
    expect(localized({ ko: 3 }, 'ko')).toBe('');
    expect(str(null)).toBe('');
    expect(str(0)).toBe('0');
  });
});

describe('inbox', () => {
  it('names the customer and previews every message kind as a sentence', () => {
    expect(customerLine(t, '김고객', '01012345678')).toBe('김고객 · 010-1234-5678');
    expect(customerLine(t, ' ', null)).toBe('이름 없음');
    expect(previewText(l, { kind: 'text', body: { text: '안녕하세요' } })).toBe('안녕하세요');
    expect(previewText(l, { kind: 'photo', body: {} })).toBe(t('chatPhoto'));
    expect(previewText(l, { kind: 'quote', body: { final_price: 45000 } })).toBe('결제 요청 · 45,000원');
    // Design v1.9 k02: a sentence for the request card, not its kind
    expect(previewText(l, { kind: 'card', body: {} })).toBe('상담이 접수됐어요');
    expect(previewText(l, { kind: 'system', body: { code: 'never_heard_of' } })).toBe(t('sysUnknown'));
    expect(previewText(l, { kind: 'future', body: null })).toBe('');
    expect(previewText(l, null)).toBe('');
    expect(topicIcon('kitchen')).toBe('svc_kitchen');
    expect(topicIcon('receipt')).toBe('faq_bubble');
    expect(topicTitle(l, 'other')).toBe('일반 문의');
  });

  it('sums up a sent payment request with the hours left to pay', () => {
    const now = new Date('2026-11-25T00:00:00Z');
    const b = {
      ...booking({ status: 0, final_price: 50000 }),
      visit_date: '2026-11-27',
      start_hour: 9,
      pay_due_at: '2026-11-26T23:00:00Z',
    };
    expect(payRequestLine(kl, b, now)).toBe('결제 요청 · 11월 27일 (금) 오전 9시 · 50,000원 · 47시간 남음');
    expect(payRequestLine(kl, { ...b, final_price: null }, now)).toBeNull();
    expect(payRequestLine(kl, { ...b, status: 1 }, now)).toBeNull();
  });

  it('shows the price against the estimate and flattens answers', () => {
    expect(payWithinHours({ payment_request_hours: 24 })).toBe(24);
    expect(payWithinHours({ payment_request_hours: 0 })).toBe(48);
    expect(payWithinHours(undefined)).toBe(48);
    expect(overrideRatio(90000, 50000)).toBe('1.8');
    expect(overrideRatio(1, 0)).toBe('-');
    expect(factLines({ rooms: 2, extra: { a: 1 }, none: null })).toEqual([
      ['rooms', '2'],
      ['extra', '{"a":1}'],
      ['none', 'null'],
    ]);
    expect(factLines(null)).toEqual([]);
  });
});

describe('schedule', () => {
  const today = '2026-11-26';
  it('queries from today, every date when searching or with past bookings, one day when picked', () => {
    expect(scheduleQuery(NO_FILTERS, today)).toEqual({ status: null, service: null, from: today, to: null, q: null });
    expect(scheduleQuery({ ...NO_FILTERS, q: ' 010 ', stage: 'requested' }, today)).toMatchObject({
      status: 0,
      from: null,
      q: '010',
    });
    expect(scheduleQuery({ ...NO_FILTERS, past: true, stage: 'done' }, today)).toMatchObject({ status: 3, from: null });
    expect(scheduleQuery({ ...NO_FILTERS, stage: 'cancelled', service: 'sofa' }, today)).toMatchObject({
      status: -1,
      service: 'sofa',
    });
    expect(scheduleQuery({ ...NO_FILTERS, stage: 'paid', day: '2026-11-27' }, today)).toMatchObject({
      status: null,
      from: '2026-11-27',
      to: '2026-11-27',
    });
  });

  it('splits status 0 by price, groups by day and counts paid days', () => {
    const consult = booking({ id: 'a', start_hour: 14 });
    const requested = booking({ id: 'b', final_price: 50000, start_hour: 9 });
    const paid = booking({ id: 'c', status: 1, visit_date: '2026-12-02' });
    const assigned = booking({ id: 'd', status: 2, visit_date: '2026-12-02' });
    expect(matchesStage('all', consult)).toBe(true);
    expect(matchesStage('consult', consult)).toBe(true);
    expect(matchesStage('consult', requested)).toBe(false);
    expect(byDay([consult, requested, paid])).toEqual([
      { date: '2026-12-01', rows: [requested, consult] },
      { date: '2026-12-02', rows: [paid] },
    ]);
    expect(paidCounts([consult, requested, paid, assigned])).toEqual({ '2026-12-02': 2 });
    const done = booking({ id: 'e', status: 3, visit_date: '2026-11-03' });
    const cancelled = booking({ id: 'f', status: -1, visit_date: '2026-11-03' });
    expect(paidCounts([paid, done, cancelled])).toEqual({ '2026-12-02': 1, '2026-11-03': 1 });
    expect(dayHeader(t, today, today, 'ko')).toMatch(/^오늘 · 11월 26일/);
    expect(dayHeader(t, '2026-11-27', today, 'ko')).toMatch(/^11월 27일/);
    expect(areaOf(booking({ address: { road_address: '서울특별시 강남구 테헤란로 1' } }))).toBe('강남구');
    expect(areaOf(booking({ address: { road_address: '세종특별자치시 한누리대로 2130' } }))).toBe('한누리대로');
    expect(areaOf(booking({}))).toBe('');
  });

  it('writes a row as design v1.9 k05: 희망 and 예상 before a payment request', () => {
    expect(shortService('에어컨 청소')).toBe('에어컨');
    expect(shortService('소독·방역')).toBe('소독·방역');
    const wish = booking({
      start_hour: 8,
      estimate: 484000,
      address: { road_address: '서울특별시 양천구 월드컵북로 115' },
    });
    expect(rowTitle(kl, wish)).toBe(`희망 오전 8시 · ${shortService(l.service('kitchen'))}`);
    expect(rowFacts(l, wish)).toBe('U-1 · 양천구 · 예상 484,000원');
    const paid = booking({ status: 1, final_price: 119000 });
    expect(rowTitle(kl, paid)).toBe(`오전 9시 · ${shortService(l.service('kitchen'))}`);
    expect(rowFacts(l, paid)).toBe('U-1 · 119,000원');
  });

  it('offers 완료 처리 only for paid visits without a partner, 취소 · 환불 until done', () => {
    expect(bookingActions({ status: 0 })).toEqual(['cancel']);
    expect(bookingActions({ status: 1 })).toEqual(['complete', 'cancel']);
    expect(bookingActions({ status: 2, pro_id: 'p1' })).toEqual(['cancel']);
    expect(bookingActions({ status: 3 })).toEqual([]);
    expect(bookingActions({ status: -1 })).toEqual([]);
    expect(paymentLine(t, l.won, { kind: 'deposit', amount: 45000, state: 'paid' })).toBe(
      '결제 · 45,000원 · 결제 완료',
    );
    expect(paymentLine(t, l.won, { kind: 'balance', amount: 1000, state: 'refunded' })).toContain(t('cRefunded'));
    expect(paymentLine(t, l.won, { amount: 1, state: 'partially_refunded' })).toContain(t('cPartRefunded'));
    expect(paymentLine(t, l.won, { amount: 1, state: 'failed' })).toContain(t('cFailed'));
    expect(paymentLine(t, l.won, { amount: 1, state: 'odd' })).toContain('odd');
    expect(paymentLine(t, l.won, { kind: 'deposit', amount: 45000, status: 'refunded' })).toContain(t('cRefunded'));
  });

  it('caps a refund at what was paid and never turns unreadable text into a full refund', () => {
    const payments = [
      { kind: 'deposit', amount: 60000, status: 'partially_refunded', refunded: 10000 },
      { kind: 'tip', amount: 5000, status: 'paid' },
      { kind: 'deposit', amount: 30000, status: 'failed' },
      { kind: 'balance', amount: 20000, state: 'paid' },
    ];
    expect(refundable(payments)).toBe(70000);
    expect(refundable()).toBe(0);
    // Empty is the only way to send null (the server's full refund).
    expect(refundInput('', 70000)).toEqual({ amount: null });
    expect(refundInput('   ', 70000)).toEqual({ amount: null });
    expect(refundInput('30,000', 70000)).toEqual({ amount: 30000 });
    expect(refundInput('0', 70000)).toEqual({ amount: 0 });
    expect(refundInput('70000', 70000)).toEqual({ amount: 70000 });
    for (const bad of ['30,000원', '3만', '1.5', '5 000', '-5000', 'abc']) {
      expect(refundInput(bad, 70000)).toEqual({ error: 'invalid' });
    }
    expect(refundInput('70001', 70000)).toEqual({ error: 'over' });
    expect(refundInput('1', 0)).toEqual({ error: 'over' });
  });
});

describe('office money (M2.4)', () => {
  const open = { status: 0, deposit: 50000 };
  it('offers nothing while the server switch is off', () => {
    expect(officeActions(open, { enabled: false }, true)).toEqual({ link: false, confirm: false, refund: false });
    expect(officeActions(open, undefined, true)).toEqual({ link: false, confirm: false, refund: false });
  });
  it('lets anyone text the link but only an admin confirm a transfer or ask for a bank refund', () => {
    expect(officeActions(open, { enabled: true, payment_mode: 'toss' }, false)).toEqual({
      link: true,
      confirm: false,
      refund: false,
    });
    expect(officeActions(open, { enabled: true, payment_mode: 'toss' }, true)).toEqual({
      link: true,
      confirm: true,
      refund: false,
    });
    const paidByTransfer = { status: 1, deposit: 50000 };
    expect(officeActions(paidByTransfer, { enabled: true, payment_mode: 'offline' }, true)).toEqual({
      link: false,
      confirm: false,
      refund: true,
    });
    expect(officeActions(paidByTransfer, { enabled: true, payment_mode: 'offline' }, false).refund).toBe(false);
    // The refund follows the cancel: a cancelled booking paid by transfer still gets it.
    expect(officeActions({ status: -1, deposit: 50000 }, { enabled: true, payment_mode: 'offline' }, true).refund).toBe(
      true,
    );
    expect(officeActions(open, { enabled: true, payment_mode: 'toss', channel: 'app' }, true).confirm).toBe(false);
  });
  it('keeps an approved bank refund on the to-transfer list until it is recorded as sent', () => {
    expect(awaitsTransfer({ manual: true, state: 'approved', transferred_at: null })).toBe(true);
    expect(awaitsTransfer({ manual: true, state: 'approved', transferred_at: '2026-12-01T00:00:00Z' })).toBe(false);
    expect(awaitsTransfer({ manual: true, state: 'pending' })).toBe(false);
    expect(awaitsTransfer({ manual: false, state: 'approved' })).toBe(false);
  });
  it('sends a bank refund only with a positive whole amount and every field', () => {
    expect(manualRefundBody('20,000', ' 국민은행 ', '110-123-456789', '홍길동')).toEqual({
      amount: 20000,
      bank: '국민은행',
      account_number: '110-123-456789',
      holder: '홍길동',
    });
    expect(manualRefundBody('0', '국민', '110', '홍')).toBeNull();
    expect(manualRefundBody('2만', '국민', '110', '홍')).toBeNull();
    expect(manualRefundBody('100', '', '110', '홍')).toBeNull();
    expect(manualRefundBody('100', '국민', '110', ' ')).toBeNull();
  });
});

describe('pricing', () => {
  it('builds fixed, unit and counts pricing from typed fields and refuses blanks', () => {
    const fixed = { type: 'fixed' as const, price: 45000, minutes: 120 };
    expect(priceTexts(fixed)).toMatchObject({ price: '45000', minutes: '120' });
    expect(pricingFrom(fixed, { price: '50000', minutes: '90' })).toEqual({ type: 'fixed', price: 50000, minutes: 90 });
    expect(pricingFrom(fixed, { price: '', minutes: '90' })).toBeNull();
    const counts = {
      type: 'counts' as const,
      multi_discount_bps: 1000,
      units: [{ label_key: 'count_1', price: 10000, minutes: 30 }],
    };
    const texts = priceTexts(counts);
    expect(texts).toMatchObject({ p0: '10000', m0: '30' });
    expect(pricingFrom(counts, { p0: '12000', m0: '40' })).toEqual({
      ...counts,
      units: [{ label_key: 'count_1', price: 12000, minutes: 40 }],
    });
    expect(pricingFrom(counts, { p0: 'x', m0: '40' })).toBeNull();
    expect(pricingFrom({ type: 'quote' }, {})).toEqual({ type: 'quote' });
    expect(serviceBody({ code: 'k', pricing: fixed }, fixed, false)).toEqual({
      pricing: fixed,
      needs_preparation: false,
      max_pyeong: null,
      content: {},
      active: false,
      sort_order: 100,
    });
  });

  it('prefills the refund the cancel policy gives (k07b)', () => {
    expect(daysBefore('2026-11-27', '2026-11-24')).toBe(3);
    expect(daysBefore('2026-11-24', '2026-11-24')).toBe(0);
    const tiers = [
      { min_days: 2, percent: 0 },
      { min_days: 1, percent: 30 },
      { min_days: 0, percent: 50 },
    ];
    expect(policyRefund(45000, 3, tiers)).toBeNull();
    expect(policyRefund(45000, 1, tiers)).toBe(31500);
    expect(policyRefund(45001, 0, tiers)).toBe(22501);
    expect(policyRefund(45000, -1, tiers)).toBeNull();
    expect(policyRefund(45000, 0, [{ min_days: 0, percent: null }])).toBeNull();
  });

  it('checks new service codes', () => {
    expect(
      newServiceBody({ code: 'deep_clean', name: '입주 청소', quote: true, price: '', minutes: '' }),
    ).toMatchObject({
      code: 'deep_clean',
      pricing: { type: 'quote' },
      content: { name: '입주 청소' },
    });
    expect(newServiceBody({ code: 'x2', name: 'n', quote: false, price: '1000', minutes: '60' })?.pricing).toEqual({
      type: 'fixed',
      price: 1000,
      minutes: 60,
    });
    expect(newServiceBody({ code: 'Bad', name: 'n', quote: true, price: '', minutes: '' })).toBeNull();
    expect(newServiceBody({ code: 'ok_code', name: ' ', quote: true, price: '', minutes: '' })).toBeNull();
    expect(newServiceBody({ code: 'ok_code', name: 'n', quote: false, price: '', minutes: '' })).toBeNull();
    // k08f: no code typed -> one from the clock; made switched off at the end; 개수 선택 rows become counts units.
    const made = newServiceBody({
      name: '베란다 청소',
      pricing: 'counts',
      price: '',
      minutes: '',
      options: [
        { name: '작은 창', price: '9000', minutes: '30' },
        { name: '', price: '', minutes: '' },
      ],
      needsPreparation: true,
    });
    expect(String(made?.code)).toMatch(/^svc_[a-z0-9]+$/);
    expect(made).toMatchObject({
      active: false,
      needs_preparation: true,
      pricing: { type: 'counts', units: [{ label_key: '작은 창', price: 9000, minutes: 30 }], multi_discount_bps: 0 },
    });
    expect(newServiceBody({ name: 'n', pricing: 'counts', price: '', minutes: '', options: [] })).toBeNull();
    expect(newServiceCode(36)).toBe('svc_10');
  });

  it('writes the k08 table cells and the drawn capacity, cancel and advanced rows', () => {
    const fixed = { type: 'fixed' as const, price: 45000, minutes: 120 };
    const unit = {
      type: 'unit' as const,
      units: [
        { label_key: 'count_1', price: 39000, minutes: 60 },
        { label_key: 'count_4', price: 84000, minutes: 180 },
      ],
    };
    expect(durationText(t, fixed)).toBe('2시간');
    expect(durationText(t, unit)).toBe('1~3시간');
    expect(durationText(t, { type: 'quote' })).toBe('—');
    const won = (n: number) => `${n.toLocaleString('ko-KR')}원`;
    const label = (k: string) => k.replace('count_', '') + '개';
    expect(estimateText(t, won, label, unit)).toBe('1개 39,000원 ~ 4개 84,000원');
    expect(estimateText(t, won, label, { ...unit, units: [unit.units[0]!] })).toBe('개당 39,000원');
    expect(estimateText(t, won, label, { type: 'counts', units: unit.units })).toBe('1개 39,000원 · 4개 84,000원');
    expect(pricingType(t, { type: 'quote' })).toBe('질문으로 계산');

    expect(
      bandText(
        [
          [7, 6],
          [12, 4],
        ],
        [12, 13],
      ),
    ).toBe('4');
    expect(bandText([], [7])).toBe('');
    expect(bandBody({ 0: '6', 2: '' }, [2])).toEqual([16, 17, 18, 19, 20].map((h) => [h, null]));

    const p = policyTexts({ policy: { tiers: [{ min_days: 2, percent: 0 }], min_fee: 0, reschedule_min_days: 2 } });
    const set = withTier(withTier(p, 0, '50'), 1, '30');
    expect(tierPercent(set, 1)).toBe('30');
    expect(policyBody(set).tiers).toEqual([
      { min_days: 2, percent: 0 },
      { min_days: 1, percent: 30 },
      { min_days: 0, percent: 50 },
    ]);

    const formula = { base_studio: 1, type_bps: { after_interior: 0, lived_in_deep_clean: 5 }, deposit_bps: 1000 };
    const texts = Object.fromEntries(
      [
        'base_studio',
        'base_one_and_half',
        'base_two_rooms',
        'base_three_rooms',
        'base_four_plus',
        'duplex',
        'per_extra_bathroom',
        'per_balcony',
        'no_elevator_high_floor',
      ].map((k) => [k, '150,000']),
    );
    expect(formulaBody(formula, { ...texts, after_interior: '10' })).toMatchObject({
      base_studio: 150000,
      deposit_bps: 1000,
      type_bps: { after_interior: 1000, lived_in_deep_clean: 5 },
    });
    expect(formulaBody(formula, { ...texts, base_studio: 'x', after_interior: '0' })).toBeNull();
    expect(peakBody({ weekend_bps: 1000, apply_to_fixed: true }, '12', true)).toMatchObject({
      weekend_bps: 1200,
      public_holiday_bps: 1200,
      apply_to_fixed: true,
    });
    expect(peakBody({ weekend_bps: 1000 }, 'x', false)).toMatchObject({ weekend_bps: 0, public_holiday_bps: 0 });
  });

  it('turns capacity, cancel policy and advanced rules into bodies', () => {
    expect(capacityBody({ 9: '2', 10: '' })).toEqual([
      [9, 2],
      [10, null],
    ]);
    const policy = policyTexts({
      policy: { tiers: [{ min_days: 3, percent: null }], min_fee: 5000, reschedule_min_days: 2 },
    });
    expect(policy).toEqual({ tiers: [{ days: '3', percent: '' }], minFee: '5000', reschedule: '2' });
    expect(policyBody({ ...policy, tiers: [{ days: '1', percent: '30' }] })).toEqual({
      tiers: [{ min_days: 1, percent: 30 }],
      min_fee: 5000,
      reschedule_min_days: 2,
    });
    expect(policyTexts({})).toEqual({ tiers: [], minFee: '0', reschedule: '2' });
    expect(bpsToPct(1250)).toBe('12.5');
    expect(pctToBps('12.5')).toBe(1250);
    expect(pctToBps('x')).toBeNull();
    const peak = RULE_FIELDS['peak-pricing'];
    const data = {
      weekend_bps: 1000,
      public_holiday_bps: 0,
      lunar_period_bps: 0,
      evening_bps: 500,
      max_bps: 3000,
      evening_start_hour: 18,
      evening_end_hour: 22,
      apply_to_fixed: false,
      extra: 1,
    };
    const texts = ruleTexts(peak, data);
    expect(texts).toMatchObject({ weekend_bps: '10', apply_to_fixed: false, evening_start_hour: '18' });
    expect(ruleBody(peak, data, { ...texts, weekend_bps: '15', apply_to_fixed: true })).toMatchObject({
      weekend_bps: 1500,
      apply_to_fixed: true,
      extra: 1,
    });
    expect(ruleBody(peak, data, { ...texts, max_bps: '' })).toBeNull();
    expect(RULE_FIELDS['quote-formula'].map((f) => f.key)).not.toContain('deposit_bps');
  });

  it('checks a service group draft like the server does', () => {
    const g = groupDraft({
      code: 'move',
      title: { ko: '이사', en: 'Move' },
      chooser: 'move',
      icon: '',
      services: ['move_in', 'move_out'],
      config: { build_age: { new: 'move_in', old: 'move_out' }, home_types: ['apartment'] },
    });
    expect(g.icon).toBe('svc_move');
    expect(groupProblem(g)).toBeNull();
    expect(groupBody(g)).toEqual({
      title: { ko: '이사', en: 'Move' },
      sort_order: 0,
      active: true,
      icon: 'svc_move',
      chooser: 'move',
      services: ['move_in', 'move_out'],
      config: { build_age: { new: 'move_in', old: 'move_out' }, home_types: ['apartment'] },
    });
    expect(groupProblem({ ...g, titleEn: '' })).toBe('cgGroupErrTitle');
    expect(groupProblem({ ...g, order: '100' })).toBe('cgGroupErrOrder');
    expect(groupProblem({ ...g, members: [] })).toBe('cgGroupErrMembers');
    expect(groupProblem({ ...g, chooser: 'direct' })).toBe('cgGroupErrDirect');
    expect(groupProblem({ ...g, homeTypes: [] })).toBe('cgGroupErrMove');
    expect(groupBody({ ...g, chooser: 'list' }).config).toEqual({});
    expect(groupDraft({ code: 'x', title: {}, chooser: '', icon: 'i', services: [] })).toMatchObject({
      chooser: 'list',
      titleKo: '',
    });
    expect(toggleIn(['a'], 'b')).toEqual(['a', 'b']);
    expect(toggleIn(['a', 'b'], 'a')).toEqual(['b']);
  });
});

describe('content and coupons', () => {
  it('keeps the languages the form does not show', () => {
    const item = {
      id: 'c1',
      kind: 'banner',
      title: { ko: '봄', en: 'Spring' },
      body: { text: { en: 'x' }, card: { label: { en: 'L' }, value: { ko: '값' } } },
      image_url: 'https://img',
      link: 'coupons',
      sort_order: 5,
      active: false,
    };
    const d = contentDraft(item, 'notice');
    expect(d).toMatchObject({
      kind: 'banner',
      title: '봄',
      cardValue: '값',
      imageUrl: 'https://img',
      order: '5',
      active: false,
    });
    expect(contentBody({ ...d, title: '여름', body: '본문' }, item)).toEqual({
      kind: 'banner',
      slug: null,
      title: { ko: '여름', en: 'Spring' },
      body: { text: { en: 'x', ko: '본문' }, card: { label: { en: 'L', ko: 'L' }, value: { ko: '값' } } },
      image_url: 'https://img',
      link: 'coupons',
      sort_order: 5,
      starts_at: null,
      ends_at: null,
      active: false,
    });
    const blank = contentDraft(null, 'legal');
    expect(blank).toMatchObject({ kind: 'legal', active: true, order: '100' });
    expect(contentBody(blank, null)).toBeNull();
    expect(contentBody({ ...blank, title: '약관', slug: 'terms' }, null)).toMatchObject({
      slug: 'terms',
      body: { card: null },
    });
  });

  it('reads phone lists, the 기한 as a day or a number of days, and recipients only for 직접 주기', () => {
    expect(parsePhones('010-1234-5678\n01012345678, 01099998888\n\n')).toEqual(['01012345678', '01099998888']);
    const f = {
      name: '첫 예약',
      amount: '5000',
      service: '',
      moment: 'manual' as const,
      until: '',
      active: true,
      phones: '01012345678',
      all: false,
    };
    expect(couponBody(f)).toEqual({
      name: '첫 예약',
      amount: 5000,
      service_code: null,
      moment: 'manual',
      expires_on: null,
      valid_days: null,
      active: true,
      phones: ['01012345678'],
      all_customers: false,
    });
    expect(couponBody({ ...f, phones: '', all: true, service: 'sofa', until: '2027-01-31' })).toMatchObject({
      service_code: 'sofa',
      expires_on: '2027-01-31',
      valid_days: null,
      phones: [],
      all_customers: true,
    });
    expect(couponBody({ ...f, moment: 'signup', until: '60', all: true })).toMatchObject({
      moment: 'signup',
      valid_days: 60,
      phones: [],
      all_customers: false,
    });
    expect(couponBody({ ...f, until: '1월 31일' })).toBeNull();
    expect(couponBody({ ...f, until: '0' })).toBeNull();
    expect(couponBody({ ...f, amount: '0' })).toBeNull();
    expect(couponBody({ ...f, name: '' })).toBeNull();
  });
});

describe('developer lock', () => {
  it('closes developer settings to every viewer but the developer, with no switch to open them', () => {
    expect(devLocked(undefined)).toBe(false);
    expect(devLocked({ features: {}, viewer_is_developer: false })).toBe(true);
    expect(devLocked({ features: { developer_guard: false }, viewer_is_developer: false })).toBe(true);
    expect(devLocked({ features: {}, viewer_is_developer: true })).toBe(false);
  });

  it('turns developer-only rules read-only for anyone but the developer', () => {
    const items: RuleItem[] = [
      { key: 'maintenance_on', type: 'bool', value: false },
      { key: 'backup_late_hours', type: 'int', value: 26 },
      { key: 'unassigned_alert_hours', type: 'int', value: 24 },
    ];
    expect(viewerItems(items, true).map((i) => i.dev_only === true)).toEqual([true, true, false]);
    expect(viewerItems(items, true).map((i) => i.read_only === true)).toEqual([true, true, false]);
    expect(viewerItems(items, false)).toEqual(items);
    expect(devOnlyKey('feature.cutover.brain')).toBe(true);
    expect(devOnlyKey('consult_first')).toBe(false);
  });

  it("asks for the new developer's email typed out before the handover", () => {
    expect(transferConfirmed(' M@u.kr ', 'm@u.kr')).toBe(true);
    expect(transferConfirmed('m@u.k', 'm@u.kr')).toBe(false);
    expect(transferConfirmed('', '')).toBe(false);
  });

  it("leaves admin rows' codes and switches to the developer", () => {
    expect(staffActionsOpen({ role: 'admin' }, true)).toBe(false);
    expect(staffActionsOpen({ role: 'admin' }, false)).toBe(true);
    expect(staffActionsOpen({ role: 'consultant' }, true)).toBe(true);
  });
});

describe('people', () => {
  it('describes staff, checks invites and lists transfer targets', () => {
    expect(staffLine(t, { role: 'admin', invited: true })).toBe(`${t('cRoleAdmin')} · ${t('cStaffInvitePending')}`);
    expect(staffLine(t, { role: 'consultant', active: true })).toBe(t('cRoleConsultant'));
    expect(staffLine(t, { role: 'admin', active: true, is_owner: true })).toBe(
      `${t('oaOwnerBadge')} · ${t('cRoleAdmin')}`,
    );
    expect(staffLine(t, { role: 'admin', active: false })).toBe(`${t('cRoleAdmin')} · ${t('cStaffInactive')}`);
    // The developer's row (server rank) has no owner or admin tag, whatever its stored role and owner flag say.
    expect(staffLine(t, { role: 'admin', active: true, is_owner: true, rank: 'developer' })).toBe(t('cRoleDeveloper'));
    const f = {
      name: '김상담',
      email: 'a@b.kr',
      phone: '010-1234-5678',
      role: 'consultant' as const,
      channel: 'copy' as const,
    };
    expect(inviteBody(f)).toEqual({
      name: '김상담',
      email: 'a@b.kr',
      phone: '01012345678',
      role: 'consultant',
      channel: 'copy',
    });
    expect(inviteBody({ ...f, email: 'nope' })).toBeNull();
    expect(inviteBody({ ...f, phone: '0212345678' })).toBeNull();
    const staff = [
      { id: 'me', role: 'admin', active: true },
      { id: 'a', role: 'admin', active: true },
      { id: 'b', role: 'consultant', active: true },
      { id: 'c', role: 'admin', active: true, invited: true },
      { id: 'd', role: 'admin', active: false },
    ];
    expect(transferTargets(staff, 'me').map((m) => m.id)).toEqual(['a']);
    expect(PASSWORD_MIN).toBe(12);
    expect(customerSubtitle(t, { phone: '01012345678', created_at: '2026-11-02T03:00:00Z' }, 'ko')).toMatch(
      /^010-1234-5678 · 가입 11월 2일/,
    );
    expect(customerSubtitle(t, { phone: '01012345678' }, 'ko')).toBe('010-1234-5678');
  });

  it('words first-run refusals', () => {
    const error = l.error;
    expect(firstRunError(t, error, new ApiError(403, 'forbidden'))).toBe(t('cWrongSetupCode'));
    expect(firstRunError(t, error, new ApiError(410, 'gone'))).toBe(t('cSetupCodeExpired'));
    expect(firstRunError(t, error, new ApiError(400, 'weak_password'))).toBe(t('cWeakPassword'));
    expect(firstRunError(t, error, new ApiError(400, 'invalid_email'))).toBe(t('cInvalidValue'));
    expect(firstRunError(t, error, new ApiError(409, 'already_set_up'))).toBe(t('err_already_set_up'));
    expect(firstRunError(t, error, new Error('x'))).toBe(t('errorGeneric'));
  });
});

describe('settings', () => {
  it('saves the business over what was there, with a valid fill colour', () => {
    const saved = {
      name: '우집사',
      kakao_channel_url: 'https://pf',
      company: { ceo: '대표', extra: 1 },
      app_versions: { partner: { min_app_version: '1' } },
      primary_color: '#1F4FD1',
    };
    const f = businessForm(saved);
    expect(f.color).toBe('#1F4FD1');
    expect(businessForm({}).color).toBe('#2F6BE3');
    const body = businessBody(saved, { ...f, color: '#2f6be3', minVersion: '2.0.0' });
    expect(body).toMatchObject({
      name: '우집사',
      kakao_channel_url: 'https://pf',
      company: { ceo: '대표', extra: 1 },
      primary_color: '#2F6BE3',
      app_versions: {
        partner: { min_app_version: '1' },
        customer: { min_app_version: '2.0.0', latest_app_version: '' },
      },
    });
    expect(businessBody(saved, { ...f, color: 'teal' })).toBeNull();
    expect(businessBody(saved, { ...f, top: { ...f.top, name: ' ' } })).toBeNull();
    expect(f.fill).toBe('');
    expect(body).toMatchObject({ fill_color: '' });
    expect(isHexColor('#ABCDEF')).toBe(true);
    expect(isHexColor('#ABC')).toBe(false);
  });

  it('keeps 버튼 채움 apart from the 대표색, empty meaning the same colour, and flags hard-to-read colours', () => {
    const saved = { name: '우집사', primary_color: '#1F4FD1', fill_color: '#2F6BE3' };
    const f = businessForm(saved);
    expect(f.fill).toBe('#2F6BE3');
    expect(businessBody(saved, { ...f, fill: ' #00bcd4 ' })).toMatchObject({
      primary_color: '#1F4FD1',
      fill_color: '#00BCD4',
    });
    expect(businessBody(saved, { ...f, fill: '' })).toMatchObject({ fill_color: '' });
    expect(businessBody(saved, { ...f, fill: 'sky' })).toBeNull();
    expect(brandTextHard('#1F4FD1')).toBe(false);
    expect(brandTextHard('#00BCD4')).toBe(true);
    expect(brandTextHard('teal')).toBe(false);
    expect(fillLabelHard('#2F6BE3')).toBe(false);
    expect(fillLabelHard('#00BCD4')).toBe(false);
    expect(fillLabelHard('#7A7A7A')).toBe(true);
    expect(fillLabelHard('')).toBe(false);
  });

  it('sends only typed card fields and checks Toss key shapes', () => {
    expect(integrationBody({ client_key: ' test_ck_1 ', secret_key: '' }, { active: true })).toEqual({
      client_key: 'test_ck_1',
      active: true,
    });
    expect(tossFormatError('client_key', 'test_ck_abc')).toBeNull();
    expect(tossFormatError('client_key', 'test_gck_abc')).toBe('invalid_client_key');
    expect(tossFormatError('secret_key', 'live_sk_x')).toBeNull();
    expect(tossFormatError('secret_key', 'nope')).toBe('invalid_secret_key');
    expect(tossFormatError('security_key', 'a'.repeat(64))).toBeNull();
    expect(tossFormatError('security_key', 'g')).toBe('invalid_security_key');
    expect(tossFormatError('active', 'x')).toBeNull();
    expect(tossFormatError('client_key', '')).toBeNull();
    const rows = [
      { code: 'card', enabled: true },
      { code: 'kakaopay', enabled: false },
      { code: 'card_billing', enabled: true },
    ];
    expect(enabledAfter(rows, 'kakaopay', true)).toEqual(['card', 'kakaopay', 'card_billing']);
    expect(enabledAfter(rows, 'card', false)).toEqual(['card_billing']);
  });

  it('labels rules and sends changed, valid values only', () => {
    expect(ruleLabelKey('max_open_quote_requests')).toBe('ruleMaxOpenQuoteRequests');
    expect(ruleLabel(t, 'max_open_quote_requests')).toBe(t('ruleMaxOpenQuoteRequests'));
    expect(ruleLabel(t, 'brand_new_key')).toBe('brand_new_key');
    const items: RuleItem[] = [
      { key: 'max_open_quote_requests', type: 'int', value: 3, min: 1, max: 1000 },
      { key: 'maintenance_on', type: 'bool', value: false },
      { key: 'maintenance_message', type: 'text', value: '' },
      { key: 'reconcile_interval_secs', type: 'int', value: 60, read_only: true },
    ];
    expect(ruleChanges(items, { max_open_quote_requests: '3', maintenance_on: false })).toEqual({
      values: {},
      invalid: [],
    });
    expect(
      ruleChanges(items, {
        max_open_quote_requests: '5',
        maintenance_on: true,
        maintenance_message: '점검',
        reconcile_interval_secs: '1',
      }),
    ).toEqual({
      values: { max_open_quote_requests: 5, maintenance_on: true, maintenance_message: '점검' },
      invalid: [],
    });
    expect(ruleChanges(items, { max_open_quote_requests: '0' }).invalid).toEqual(['max_open_quote_requests']);
    expect(ruleChanges(items, { max_open_quote_requests: 'x' }).invalid).toEqual(['max_open_quote_requests']);
  });

  it('shows custom notification text over the built-in one', () => {
    const item = {
      kind: 'k',
      ko: { default: { title: 'T', body: 'B' }, custom: { title: 'CT', body: 'CB' } },
      en: { default: { title: 'ET', body: 'EB' }, custom: null },
    };
    expect(shownText(item, 'ko')).toEqual({ title: 'CT', body: 'CB', custom: true });
    expect(shownText(item, 'en')).toEqual({ title: 'ET', body: 'EB', custom: false });
    expect(shownText({}, 'ko')).toEqual({ title: '', body: '', custom: false });
  });

  it('words health checks and checks the alert settings', () => {
    const st = { db: { size_bytes: 10_485_760 } };
    expect(checkValue(t, st, { key: 'db', value: 4 })).toBe(t('oCheckDbValue', { ms: '4', mb: '10' }));
    expect(checkValue(t, st, { key: 'disk', value: null })).toBe(t('oNoData'));
    expect(checkValue(t, st, { key: 'disk', value: 40 })).toBe(t('oCheckDiskValue', { pct: '40' }));
    expect(checkValue(t, st, { key: 'backup', value: null })).toBe(t('oCheckBackupNone'));
    expect(checkValue(t, st, { key: 'backup', value: 3 })).toBe(t('oCheckBackupValue', { hours: '3' }));
    expect(checkValue(t, st, { key: 'errors', value: 2 })).toBe(t('oCheckErrorsValue', { count: '2' }));
    expect(checkValue(t, st, { key: 'payments', value: 1 })).toBe(t('oCheckPaymentsValue', { count: '1' }));
    expect(checkValue(t, st, { key: 'webhook', value: 0 })).toBe(t('oCheckWebhookValue', { count: '0' }));
    const saved = { rules: { tax_deadline: false } };
    expect(alertsBody(saved, { rules: { sms_failing: false }, from: '22', to: '8', phone: '010-1234-5678' })).toEqual({
      rules: { tax_deadline: false, sms_failing: false },
      quiet_start: 22,
      quiet_end: 8,
      alert_phone: '01012345678',
    });
    expect(alertsBody(saved, { rules: {}, from: '24', to: '8', phone: '' })).toBeNull();
    expect(alertsBody(saved, { rules: {}, from: '1', to: '8', phone: '021234' })).toBeNull();
  });

  it('builds audit periods in Korea days and words actions', () => {
    const now = new Date('2026-11-26T03:00:00Z');
    expect(periodQuery('today', now)).toEqual({ from: '2026-11-26', to: '2026-11-26' });
    expect(periodQuery('week', now)).toEqual({ from: '2026-11-20', to: '2026-11-26' });
    expect(periodQuery('month', now).from).toBe('2026-10-28');
    expect(periodQuery('all', now)).toEqual({});
    expect(auditStamp('2026-11-26T05:05:00Z')).toBe('2026.11.26 14:05');
    expect(auditStamp('nope')).toBe('nope');
    expect(auditStamp('2026-11-26T05:05:00Z', 'en')).toBe('Nov 26, 2026, 2:05 PM');
    expect(actionLabel(t, 'staff.create')).toBe(t('audActStaffCreate'));
    expect(actionLabel(t, 'x.y')).toBe(t('audOtherAction'));
    expect(actorName(t, { actor_name: '김직원' })).toBe('김직원');
    expect(actorName(t, { actor_role: 'system' })).toBe(t('audRoleSystem'));
    expect(actorName(t, {})).toBe(t('audUnknownActor'));
  });

  it('confirms deletion by phone and lists handled requests', () => {
    expect(phoneMatches('010-1234-5678', '01012345678')).toBe(true);
    expect(phoneMatches('', '')).toBe(false);
    expect(phoneMatches('01000000000', '01012345678')).toBe(false);
    expect(
      requestLine(t, { kind: 'delete', status: 'failed', staff_name: '김직원', created_at: '2026-11-26T05:05:00Z' }),
    ).toBe(`${t('prqKindDelete')} · ${t('prqStatusFailed')} · 김직원 · 2026.11.26 14:05`);
    expect(requestLine(t, { kind: 'export', status: 'done' })).toBe(`${t('prqKindExport')} · ${t('prqStatusDone')}`);
  });
});

describe('dates used by the payment request', () => {
  it('keeps the 180-day window in Korea days', () => {
    expect(addDays(seoulDate(new Date('2026-11-26T00:00:00Z')), 180)).toBe('2027-05-25');
  });
});

describe('browser files', () => {
  it('picks a file through a file input and saves bytes through a download link', async () => {
    const g = globalThis as unknown as { document?: unknown };
    const saved = { document: g.document, create: URL.createObjectURL, revoke: URL.revokeObjectURL };
    const file = new Blob(['png']);
    const input: { accept?: string; type?: string; files?: Blob[]; onchange?: () => void; click: () => void } = {
      click: () => input.onchange?.(),
      files: [file],
    };
    const link: { href?: string; download?: string; click: () => void } = { click: jest.fn() };
    g.document = { createElement: (tag: string) => (tag === 'input' ? input : link) };
    URL.createObjectURL = () => 'blob:1';
    const revoke = jest.fn();
    URL.revokeObjectURL = revoke;
    try {
      expect(await pickFile('image/png')).toBe(file);
      expect(input).toMatchObject({ type: 'file', accept: 'image/png' });
      jest.useFakeTimers();
      saveBlob(file, 'customer-u1.csv');
      expect(link).toMatchObject({ href: 'blob:1', download: 'customer-u1.csv' });
      expect(link.click).toHaveBeenCalled();
      // Revoked later, not right after the click, which some browsers take as a cancelled download.
      expect(revoke).not.toHaveBeenCalled();
      jest.runAllTimers();
      expect(revoke).toHaveBeenCalledWith('blob:1');
    } finally {
      jest.useRealTimers();
      g.document = saved.document;
      URL.createObjectURL = saved.create;
      URL.revokeObjectURL = saved.revoke;
    }
  });
});

describe('sendsOnEnter', () => {
  it('sends on Ctrl+Enter (design v1.9): a plain Enter breaks the line, a Hangul syllable in progress never sends', () => {
    expect(sendsOnEnter({ key: 'Enter', ctrlKey: true })).toBe(true);
    expect(sendsOnEnter({ key: 'Enter', metaKey: true })).toBe(true);
    expect(sendsOnEnter({ key: 'Enter' })).toBe(false);
    expect(sendsOnEnter({ key: 'Enter', ctrlKey: true, isComposing: true })).toBe(false);
    expect(sendsOnEnter({ key: 'Enter', ctrlKey: true, keyCode: 229 })).toBe(false);
    expect(sendsOnEnter({ key: 'a', ctrlKey: true })).toBe(false);
  });
});

describe('검색 · 명령 (k00a)', () => {
  const sections = [
    { slug: 'inbox', icon: 'c_chat', name: '상담함' },
    { slug: 'pricing', icon: 'c_pricing', name: '서비스 가격' },
  ];
  const services = [
    { code: 'aircon', name: '에어컨 청소' },
    { code: 'kitchen', name: '주방 청소' },
  ];
  const price = (name: string) => `서비스 가격 › ${name}`;

  it('opens with Ctrl K or ⌘K', () => {
    expect(opensCommand({ key: 'k', ctrlKey: true })).toBe(true);
    expect(opensCommand({ key: 'K', metaKey: true })).toBe(true);
    expect(opensCommand({ key: 'k' })).toBe(false);
  });

  it('finds menus by name and services as their price row, only for a viewer with 서비스 가격', () => {
    expect(menuRows('', sections, services, price, '가격 수정')).toEqual([]);
    const rows = menuRows('에어컨', sections, services, price, '가격 수정');
    expect(rows.map((r) => [r.title, r.note, r.href])).toEqual([
      ['서비스 가격 › 에어컨 청소', '가격 수정', '/pricing'],
    ]);
    expect(menuRows('상담', sections, services, price, '').map((r) => r.href)).toEqual(['/inbox']);
    expect(menuRows('에어컨', sections.slice(0, 1), services, price, '')).toEqual([]);
  });
});

describe('payout accounts (M2.4 maker-checker)', () => {
  const t = ((key: string, args?: Record<string, unknown>) => (args ? `${key}:${JSON.stringify(args)}` : key)) as never;
  const row = {
    pro_id: 'p1',
    verified_at: null,
    changed_at: '2026-12-01T00:00:00Z',
    changed_by: 'a1',
    changed_by_name: '김',
  };
  it('never offers the approval to the admin who typed the change', () => {
    expect(canApprove(row, 'a1')).toBe(false);
    expect(canApprove(row, 'a2')).toBe(true);
    expect(canApprove({ ...row, changed_by: null }, 'a1')).toBe(true);
    expect(canApprove({ ...row, verified_at: '2026-12-01T01:00:00Z' }, 'a2')).toBe(false);
    expect(canApprove({ ...row, changed_at: null }, 'a2')).toBe(false);
  });
  it('says who typed it', () => {
    expect(payeeBy(t, { ...row, changed_by: null }, 'a1')).toBe('cPayeeBySelf');
    expect(payeeBy(t, row, 'a1')).toBe('cPayeeByMe');
    expect(payeeBy(t, row, 'a2')).toBe('cPayeeByStaff:{"name":"김"}');
  });
  it('types accounts only for team leaders, workers and the pool', () => {
    expect(
      crewPros([
        { id: 'a', kind: 'partner' },
        { id: 'b', kind: 'crew' },
        { id: 'c', kind: 'pool' },
      ]).map((p) => p.id),
    ).toEqual(['b', 'c']);
    expect(payeeAccountBody(' 신한 ', '110-555-123456', '이영희')).toEqual({
      bank: '신한',
      account_number: '110-555-123456',
      holder: '이영희',
    });
    expect(payeeAccountBody('신한', ' ', '이영희')).toBeNull();
  });
});

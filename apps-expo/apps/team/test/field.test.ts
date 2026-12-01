import { describe, expect, it } from '@jest/globals';

import type { SettleRow } from '@uzipsa/api';

import { amountOf, extraInput, fieldSteps, kstStamp, settleDraft, settleItems, smsUrl } from '../src/field';

const row = (over: Partial<SettleRow>): SettleRow => ({
  settle_kind: 'toss',
  state: 'pending',
  gross: 300000,
  fee: 60000,
  net: 240000,
  tip: 0,
  collected: 0,
  office_due: 0,
  expense_amount: 0,
  expense_note: null,
  settled_at: null,
  approved_at: null,
  in_payout: false,
  booking_id: 'b1',
  number: 'N-1',
  district_code: '11680',
  start_hour: 9,
  price: 300000,
  extra_amount: 0,
  extra_note: null,
  deposit: 50000,
  discount: 0,
  paid_amount: 50000,
  owed: 250000,
  balance_collect: null,
  ...over,
});

describe('field inputs', () => {
  it('reads amounts typed with commas and refuses anything else', () => {
    expect(amountOf('30,000')).toBe(30000);
    expect(amountOf(' 1 000 ')).toBe(1000);
    expect(amountOf('3만')).toBeNull();
    expect(amountOf('-1')).toBeNull();
    expect(amountOf('')).toBeNull();
  });

  it('needs a reason for any extra charge and keeps it under the cap', () => {
    expect(extraInput('0', '')).toEqual({ amount: 0, note: '' });
    expect(extraInput('30,000', ' 베란다 ')).toEqual({ amount: 30000, note: '베란다' });
    expect(extraInput('30000', '')).toBeNull();
    expect(extraInput('5000001', 'x')).toBeNull();
  });

  it('shows send times in Korea time', () => {
    expect(kstStamp('2026-12-01T15:30:00Z')).toBe('12.02 00:30');
    expect(kstStamp('nope')).toBe('nope');
  });

  it('builds a text link for each platform', () => {
    expect(smsUrl('010-1234-5678', '안녕 & 반가워', 'ios')).toBe(
      `sms:01012345678&body=${encodeURIComponent('안녕 & 반가워')}`,
    );
    expect(smsUrl('01012345678', 'a', 'android')).toBe('sms:01012345678?body=a');
  });

  it('locks the extra once the balance text went, and everything once the day is confirmed', () => {
    expect(fieldSteps({ balance_requested_at: null, settlement: null })).toEqual({
      locked: false,
      extra: true,
      balance: true,
    });
    expect(fieldSteps({ balance_requested_at: 'T', settlement: null }).extra).toBe(false);
    const approved = row({ approved_at: 'T' });
    expect(fieldSteps({ balance_requested_at: null, settlement: approved })).toEqual({
      locked: true,
      extra: false,
      balance: false,
    });
  });
});

describe('daily settle form', () => {
  it('starts from what was settled, else the leader collects what is still owed', () => {
    const d = settleDraft([
      row({ booking_id: 'a' }),
      row({ booking_id: 'b', owed: 0 }),
      row({ booking_id: 'c', balance_collect: 'office' }),
      row({
        booking_id: 'd',
        settled_at: 'T',
        settle_kind: 'office_collected',
        expense_amount: 15000,
        expense_note: '주차',
      }),
    ]);
    expect(d.a?.collect).toBe('leader');
    expect(d.b?.collect).toBe('office');
    expect(d.c?.collect).toBe('office');
    expect(d.d).toEqual({ collect: 'office', expense: '15000', note: '주차' });
  });

  it('sends every open job and stops at the first row to fix', () => {
    const rows = [
      row({ booking_id: 'a' }),
      row({ booking_id: 'b', owed: 0 }),
      row({ booking_id: 'z', approved_at: 'T' }),
    ];
    const draft = {
      a: { collect: 'leader' as const, expense: '', note: '' },
      b: { collect: 'office' as const, expense: '15,000', note: '주차비' },
      z: { collect: 'office' as const, expense: '', note: '' },
    };
    expect(settleItems(rows, draft)).toEqual({
      items: [
        { booking_id: 'a', collect: 'leader' },
        { booking_id: 'b', collect: 'office', expense_amount: 15000, expense_note: '주차비' },
      ],
    });
    expect(settleItems(rows, { ...draft, b: { collect: 'office', expense: '15000', note: ' ' } })).toEqual({
      bookingId: 'b',
      problem: 'note',
    });
    expect(settleItems(rows, { ...draft, b: { collect: 'office', expense: '2,000,000', note: 'x' } })).toEqual({
      bookingId: 'b',
      problem: 'expense',
    });
    expect(settleItems(rows, { ...draft, b: { collect: 'leader', expense: '', note: '' } })).toEqual({
      bookingId: 'b',
      problem: 'nothing_owed',
    });
  });
});

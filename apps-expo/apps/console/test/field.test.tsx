import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { FieldState, LeaderDay, SettleRow } from '@uzipsa/api';
import { seoulDate } from '@uzipsa/domain';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { groupsFor } from '../src/nav';
import { balanceLine, extraBody, FieldCard } from '../src/screens/field-card';
import FieldSettleScreen, { dayActions } from '../src/screens/field-settle';
import { fail, mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const FIELD: FieldState = {
  photos: { before: ['/v1/files/a.jpg?sig=1'], after: [] },
  photo_counts: { before: 1, after: 0 },
  inspection: null,
  inspection_notice: '검수 문구',
  extra_amount: 30000,
  extra_note: '베란다',
  balance_requested_at: null,
  balance_collect: null,
  visit_guide_sent_at: null,
  settlement: null,
};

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

describe('field helpers', () => {
  it('words the balance request by who collects it', () => {
    expect(balanceLine(t, FIELD, (s) => s)).toBe(t('fldNotSent'));
    expect(balanceLine(t, { balance_requested_at: 'T', balance_collect: 'office' }, (s) => s)).toBe(
      `${t('fldCollectOffice')} · T`,
    );
    expect(balanceLine(t, { balance_requested_at: 'T', balance_collect: null }, (s) => s)).toBe(
      `${t('fldCollectLeader')} · T`,
    );
  });

  it('takes an extra correction only in range and with a reason', () => {
    expect(extraBody('0', '')).toEqual({ amount: 0, note: '' });
    expect(extraBody('10000', ' 정정 ')).toEqual({ amount: 10000, note: '정정' });
    expect(extraBody('10000', ' ')).toBeNull();
    expect(extraBody('5000001', 'x')).toBeNull();
    expect(extraBody('abc', 'x')).toBeNull();
  });

  it('offers confirm for settled rows and reopen for confirmed rows not paid out', () => {
    expect(dayActions({ items: [row({})] })).toEqual({ approve: false, undo: false });
    expect(dayActions({ items: [row({ settled_at: 'T' })] })).toEqual({ approve: true, undo: false });
    expect(dayActions({ items: [row({ settled_at: 'T', approved_at: 'T' })] })).toEqual({ approve: false, undo: true });
    expect(dayActions({ items: [row({ settled_at: 'T', approved_at: 'T', in_payout: true })] })).toEqual({
      approve: false,
      undo: false,
    });
  });

  it('lists leader settles only while the team app switch is on', () => {
    const slugs = (f?: Record<string, boolean>) =>
      groupsFor('staff_consultant', f).flatMap((g) => g.sections.map((x) => x.slug));
    expect(slugs()).not.toContain('field-settle');
    expect(slugs({ team_app: true })).toContain('field-settle');
  });
});

describe('현장 진행 card', () => {
  it('stays hidden while the team app is off', async () => {
    await mount(<FieldCard bookingId="b1" />, { 'GET /v1/admin/bookings/b1/field': fail(404, 'not_found') });
    await waitFor(() => expect(screen.queryByText(t('fldTitle'))).toBeNull());
  });

  it('shows counts and the extra, and lets an admin correct it', async () => {
    const { calls } = await mount(<FieldCard bookingId="b1" />, {
      'GET /v1/admin/bookings/b1/field': FIELD,
      'PUT /v1/admin/bookings/b1/extra': FIELD,
    });
    expect(await screen.findByText(t('fldTitle'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('fldPhotoCounts', { before: 1, after: 0 }))).toBeTruthy();
    expect(screen.getByText(t('fldNoSign'))).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: t('fldExtraFix') })[0]!);
    await fireEvent.changeText(screen.getByLabelText(t('fldExtraAmount')), '10000');
    await fireEvent.changeText(screen.getByLabelText(t('fldExtraNote')), '정정');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() =>
      expect(sent(calls, 'PUT /v1/admin/bookings/b1/extra')[0]?.body).toEqual({ amount: 10000, note: '정정' }),
    );
  });

  it('offers no correction to a consultant', async () => {
    await mount(<FieldCard bookingId="b1" />, { 'GET /v1/admin/bookings/b1/field': FIELD }, 'staff_consultant');
    expect(await screen.findByText(t('fldTitle'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByRole('button', { name: t('fldExtraFix') })).toBeNull();
  });
});

describe('팀장 정산 screen', () => {
  const day = seoulDate();
  const leader: LeaderDay = {
    pro_id: 'p1',
    name: '박팀장',
    items: [row({ settled_at: 'T', settle_kind: 'leader_collected', state: 'offset', net: -14000, collected: 270000 })],
    totals: { collected: 270000, office_due: 14000, expense: 0, payout: 0 },
    settled: 1,
    approved: 0,
  };

  it('says the switch is off when the server hides it', async () => {
    await mount(<FieldSettleScreen />, { 'GET /v1/admin/field-settles': fail(404, 'not_found') });
    expect(await screen.findByText(t('fldOff'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('confirms a leader day after the password', async () => {
    const { calls } = await mount(<FieldSettleScreen />, {
      'GET /v1/admin/field-settles': { date: day, leaders: [leader] },
      'POST /v1/admin/field-settles/approve': needsStepUp({ ok: true, rows: 1 }),
      ...STEP_UP,
    });
    expect(await screen.findByText('박팀장')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('fldApprove') }));
    await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
    await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/field-settles/approve')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/field-settles/approve')[1]?.body).toEqual({ pro_id: 'p1', date: day });
  });
});

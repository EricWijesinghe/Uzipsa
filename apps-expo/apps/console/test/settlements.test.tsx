import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { seoulDate } from '@uzipsa/domain';

import { findSection, groupsFor } from '../src/nav';
import { sellerBody } from '../src/screens/payout-dialogs';
import SettlementsScreen, { holdAction, payoutButtons } from '../src/screens/settlements';
import { fail, mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

const line = {
  id: 's1',
  state: 'pending',
  payout_id: null,
  net: 90000,
  payout_date: '2030-01-12',
  settle_kind: 'office_collected',
  office_due: 0,
  expense_amount: 5000,
  team_name: '김팀장 팀',
  pro_name: '김팀장',
  number: 'B-100',
};
const tossPayout = {
  id: 'po1',
  pro_id: 'p1',
  pro_name: '김팀장',
  team_name: '',
  bank: '국민',
  account_last4: '1234',
  amount: 100000,
  income_tax: 3000,
  local_tax: 300,
  net: 96700,
  payout_date: '2030-01-12',
  provider: 'toss',
  state: 'requested',
  failure_reason: null,
  tax_type: 'freelancer',
};
const ambiguous = { ...tossPayout, id: 'po2', failure_reason: 'timeout' };

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('정산 logic', () => {
  it('holds only a pending line not yet in a payout, and releases a held one', () => {
    expect(holdAction(line)).toBe('hold');
    expect(holdAction({ ...line, payout_id: 'po1' })).toBeNull();
    expect(holdAction({ ...line, state: 'held' })).toBe('release');
    expect(holdAction({ ...line, state: 'offset' })).toBeNull();
    expect(holdAction({ ...line, state: 'paid' })).toBeNull();
  });

  it('offers the previous console steps per payout state', () => {
    const o = { unreachable: false, developer: false };
    expect(payoutButtons({ ...tossPayout, provider: 'manual' }, o)).toEqual(['account', 'confirm', 'fail', 'tax']);
    expect(payoutButtons(tossPayout, o)).toEqual(['send', 'fail', 'tax', 'seller']);
    expect(payoutButtons({ ...tossPayout, state: 'sent' }, o)).toEqual(['sync', 'tax']);
    expect(payoutButtons({ ...tossPayout, state: 'failed' }, o)).toEqual(['retry', 'tax', 'seller']);
    expect(payoutButtons({ ...tossPayout, state: 'paid' }, o)).toEqual(['tax']);
    // An unanswered send: no plain fail; not-sent only for the developer once Toss could not answer.
    expect(payoutButtons(ambiguous, o)).toEqual(['send', 'checkToss', 'tax', 'seller']);
    expect(payoutButtons(ambiguous, { unreachable: true, developer: false })).not.toContain('notSent');
    expect(payoutButtons(ambiguous, { unreachable: true, developer: true })).toContain('notSent');
  });

  it('builds the Toss seller body only when every field is right', () => {
    const f = {
      type: 'individual' as const,
      name: ' 김팀장 ',
      representative: '',
      registrationNo: '',
      email: 'a@b.kr',
      phone: '010-1234-5678',
    };
    expect(sellerBody(f)).toEqual({
      business_type: 'individual',
      name: '김팀장',
      email: 'a@b.kr',
      phone: '01012345678',
    });
    expect(sellerBody({ ...f, email: 'nope' })).toBeNull();
    expect(sellerBody({ ...f, phone: '0101234' })).toBeNull();
    expect(sellerBody({ ...f, type: 'company' })).toBeNull();
    expect(sellerBody({ ...f, type: 'company', representative: '김대표', registrationNo: '123-45-67890' })).toEqual({
      business_type: 'company',
      name: '김팀장',
      representative: '김대표',
      registration_no: '1234567890',
      email: 'a@b.kr',
      phone: '01012345678',
    });
  });

  it('lists 정산 for admins only (the server ranks every settlement route admin)', () => {
    const slugs = (role: string) => groupsFor(role).flatMap((g) => g.sections.map((sct) => sct.slug));
    expect(slugs('staff_admin')).toContain('settlements');
    expect(slugs('staff_consultant')).not.toContain('settlements');
    expect(findSection('settlements', 'staff_consultant')).toBeUndefined();
  });
});

describe('정산 · 지급', () => {
  it('filters lines by state, holds one, and runs payouts for today with the password again', async () => {
    const { calls } = await mount(<SettlementsScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: {}, viewer_is_developer: false },
      'GET /v1/admin/settlements': [line],
      'POST /v1/admin/settlements/s1/hold': { ok: true },
      'POST /v1/admin/settlements/run-payouts': needsStepUp([tossPayout]),
      'GET /v1/admin/settlements/payouts': [tossPayout],
    });
    expect(await screen.findByText('김팀장 팀 · B-100')).toBeTruthy();
    expect(screen.getByText(new RegExp(t('fldExpense')))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('pS_offset') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/settlements').at(-1)?.query).toBe('?state=offset'));
    await fireEvent.press(screen.getByRole('button', { name: t('cAllStatus') }));

    // The 보류 state chip shares the word; the row's button comes last.
    await fireEvent.press((await screen.findAllByRole('button', { name: t('cHold') })).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/settlements/s1/hold')[0]?.body).toEqual({ hold: true }));

    await fireEvent.press(screen.getAllByRole('button', { name: t('cRunPayouts') })[0]!);
    await fireEvent.press((await screen.findAllByRole('button', { name: t('cRunPayouts') })).at(-1)!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/settlements/run-payouts')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/settlements/run-payouts')[1]?.body).toEqual({ date: seoulDate() });
    // The payouts tab opens after a run.
    expect(await screen.findByText('김팀장 · 국민 1234')).toBeTruthy();
  });

  it('sends a payout idempotently and marks another failed with a reason', async () => {
    const { calls } = await mount(<SettlementsScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: {}, viewer_is_developer: false },
      'GET /v1/admin/settlements': [],
      'GET /v1/admin/settlements/payouts': [tossPayout],
      'POST /v1/admin/settlements/payouts/po1/send': needsStepUp({ id: 'po1', state: 'sent' }),
      'POST /v1/admin/settlements/payouts/po1/fail': needsStepUp({ id: 'po1', state: 'failed' }),
    });
    expect(await screen.findByText(t('stlEmpty'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('poTabPayouts') }));
    expect(await screen.findByText(/96,700/)).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('poSend') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/settlements/payouts/po1/send')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/settlements/payouts/po1/send')[1]?.headers.get('Idempotency-Key')).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('poMarkFailed') }));
    await fireEvent.changeText(await screen.findByLabelText(t('poReasonTitle')), '계좌 오류');
    await fireEvent.press(screen.getAllByRole('button', { name: t('poMarkFailed') }).at(-1)!);
    await waitFor(() =>
      expect(sent(calls, 'POST /v1/admin/settlements/payouts/po1/fail').at(-1)?.body).toEqual({ reason: '계좌 오류' }),
    );
  });

  it('lets the developer state an unanswered send never left once Toss cannot answer', async () => {
    const { calls } = await mount(<SettlementsScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: {}, viewer_is_developer: true },
      'GET /v1/admin/settlements': [],
      'GET /v1/admin/settlements/payouts': [ambiguous],
      'POST /v1/admin/settlements/payouts/po2/sync': fail(503, 'provider_unreachable'),
      'POST /v1/admin/settlements/payouts/po2/not-sent': needsStepUp({ id: 'po2', state: 'failed' }),
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('poTabPayouts') }));
    await fireEvent.press(await screen.findByRole('button', { name: t('poCheckToss') }));
    expect(screen.queryByRole('button', { name: t('poMarkFailed') })).toBeNull();
    await fireEvent.press(await screen.findByRole('button', { name: t('poNotSent') }));

    const confirm = await screen.findByRole('button', { name: t('poNotSentConfirm') });
    await fireEvent.press(confirm);
    expect(sent(calls, 'POST /v1/admin/settlements/payouts/po2/not-sent')).toHaveLength(0);
    await fireEvent.press(screen.getByRole('checkbox', { name: t('poNotSentChecked') }));
    await fireEvent.press(screen.getByRole('button', { name: t('poNotSentConfirm') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/settlements/payouts/po2/not-sent')).toHaveLength(2));
  });

  it('reveals a manual payout account only on request', async () => {
    const { calls } = await mount(<SettlementsScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: {}, viewer_is_developer: false },
      'GET /v1/admin/settlements': [],
      'GET /v1/admin/settlements/payouts': [{ ...tossPayout, provider: 'manual' }],
      'GET /v1/admin/settlements/payouts/po1/account': needsStepUp({
        bank: '국민',
        holder: '김팀장',
        account: '123456781234',
        amount: 96700,
        gross: 100000,
      }),
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('poTabPayouts') }));
    await fireEvent.press(await screen.findByRole('button', { name: t('poShowAccount') }));
    expect(sent(calls, 'GET /v1/admin/settlements/payouts/po1/account')).toHaveLength(0);
    await fireEvent.press(screen.getAllByRole('button', { name: t('poShowAccount') }).at(-1)!);
    await stepUp();
    expect(await screen.findByText(/123456781234/)).toBeTruthy();
  });
});

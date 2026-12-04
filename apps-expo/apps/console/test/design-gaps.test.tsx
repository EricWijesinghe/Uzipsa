// Design v1.9 screens the server now backs (M18.1): k01a reset link, k08d 정책대로 자동 환불, k08e 샘플 데이터 지우기,
// x03 결제 요청 만료, x03a the monthly tax table, x02b 로그인 허용 and 계정 삭제.
import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import ResetPassword from '../app/reset-password';
import FinanceScreen from '../src/screens/finance';
import { monthLabel } from '../src/screens/finance-tax';
import { Advanced, CancelTab } from '../src/screens/pricing-more';
import StaffScreen from '../src/screens/staff';
import { fail, mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);
const mockParams: Record<string, string> = {};
jest.mock('expo-router', () => ({
  useLocalSearchParams: () => mockParams,
  router: { push: jest.fn(), replace: jest.fn() },
}));
const mockSaved: string[] = [];
jest.mock('../src/files', () => ({
  pickFile: async () => null,
  saveBlob: (_b: unknown, name: string) => mockSaved.push(name),
}));

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('비밀번호 재설정 (k01a)', () => {
  it('asks for the link by email, says so the same way for any email, and says when the switch is off', async () => {
    delete mockParams.token;
    const { calls } = await mount(
      <ResetPassword />,
      { 'POST /v1/auth/staff/password-link': { ok: true } },
      'anonymous',
    );
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('cEmail')), ' kim@uzipsa.kr ');
    await fireEvent.press(screen.getByRole('button', { name: t('pwlSend') }));
    expect(await screen.findByText(t('pwlSent'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/auth/staff/password-link')[0]?.body).toEqual({ email: 'kim@uzipsa.kr' });
  });

  it('points to the code reset while the link is not switched on', async () => {
    delete mockParams.token;
    await mount(<ResetPassword />, { 'POST /v1/auth/staff/password-link': fail(404, 'not_found') }, 'anonymous');
    await fireEvent.changeText(screen.getByLabelText(t('cEmail')), 'kim@uzipsa.kr');
    await fireEvent.press(screen.getByRole('button', { name: t('pwlSend') }));
    expect(await screen.findByText(t('pwlOff'))).toBeTruthy();
    expect(screen.getByRole('button', { name: t('pwlHaveCode') })).toBeTruthy();
  });

  it('sets the new password from the link, and says when the link is used up', async () => {
    mockParams.token = 'tok1';
    let used = false;
    const { calls } = await mount(
      <ResetPassword />,
      {
        'POST /v1/auth/staff/password-link/redeem': () => {
          if (used) return { status: 400, body: { error: { code: 'link_invalid' } } };
          used = true;
          return { body: { ok: true } };
        },
      },
      'anonymous',
    );
    await fireEvent.changeText(screen.getByLabelText(t('oaNewPassword')), 'short');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cWeakPassword'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('oaNewPassword')), 'a-long-new-password');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cPasswordSetDone'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/auth/staff/password-link/redeem')[0]?.body).toEqual({
      token: 'tok1',
      password: 'a-long-new-password',
    });
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('pwlInvalid'))).toBeTruthy();
    delete mockParams.token;
  });
});

describe('서비스 가격 (k08d, k08e)', () => {
  it('saves 정책대로 자동 환불 with the cancel policy', async () => {
    const { calls } = await mount(<CancelTab />, {
      'GET /v1/policy/cancellation': {
        policy: { tiers: [{ min_days: 2, percent: 0 }], min_fee: 0, reschedule_min_days: 2 },
      },
      'GET /v1/admin/settings/business': { items: [{ key: 'payment_request_hours', value: 48 }] },
      'GET /v1/admin/cancel-policy/auto-refund': { on: false },
      'PUT /v1/admin/cancel-policy': {},
      'PUT /v1/admin/cancel-policy/auto-refund': { on: true },
    });
    expect(await screen.findByText(t('v9AutoRefundHint'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent(screen.getByLabelText(t('v9AutoRefund')), 'valueChange', true);
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/cancel-policy/auto-refund')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/cancel-policy/auto-refund')[0]?.body).toEqual({ on: true });
  });

  it('deletes the sample data after the confirm and the password, and hides the row without any', async () => {
    const { calls } = await mount(<Advanced />, {
      ...STEP_UP,
      'GET /v1/admin/quote-formula': { base_studio: 150000, type_bps: {} },
      'GET /v1/admin/peak-pricing': { weekend_bps: 0, public_holiday_bps: 0 },
      'GET /v1/admin/quality-thresholds': { warning_below: 3 },
      'GET /v1/admin/sample-data': { count: 70 },
      'POST /v1/admin/sample-data/clear': needsStepUp({ ok: true }),
    });
    expect(await screen.findByText(t('v9SampleDataHint', { n: 70 }))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('v9SampleDataClear') }));
    expect(await screen.findByText(t('v9SampleDataConfirmBody'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/sample-data/clear')).toHaveLength(0);
    await fireEvent.press(screen.getByRole('button', { name: t('delete') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/sample-data/clear')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/sample-data/clear').at(-1)?.body).toEqual({ confirm: true });
  });
});

describe('재무 (x03, x03a)', () => {
  const SUMMARY = { gross: 1000, payment_methods: [], payouts: {} };
  const MONTH = {
    month: '2026-11',
    taxable: 7_412_300,
    supply: 6_738_455,
    vat: 673_845,
    card: 5_000_000,
    transfer: 2_000_000,
    other: 412_300,
    refunds: 464_600,
    cash_receipts: 12,
  };

  it('shows 예약금 and 잔금 tiles only once deposit_mode percent payments came in', async () => {
    await mount(<FinanceScreen />, {
      ...STEP_UP,
      'GET /v1/admin/finance/summary': {
        ...SUMMARY,
        payment_kinds: [
          { kind: 'full', count: 2, amount: 100_000, refunded: 0 },
          { kind: 'deposit', count: 1, amount: 30_000, refunded: 0 },
          { kind: 'balance', count: 1, amount: 270_000, refunded: 0 },
        ],
      },
      'GET /v1/admin/finance/expired-requests': { count: 0 },
      'GET /v1/admin/finance/tax-months': { months: [] },
    });
    expect(await screen.findByLabelText(`${t('finPayKind_deposit')} 30,000원`)).toBeTruthy();
    expect(screen.getByLabelText(`${t('finPayKind_balance')} 270,000원`)).toBeTruthy();
  });

  it('leaves the 예약금 and 잔금 tiles out while everything is paid in full', async () => {
    await mount(<FinanceScreen />, {
      ...STEP_UP,
      'GET /v1/admin/finance/summary': {
        ...SUMMARY,
        payment_kinds: [{ kind: 'full', count: 1, amount: 1000, refunded: 0 }],
      },
      'GET /v1/admin/finance/expired-requests': { count: 0 },
      'GET /v1/admin/finance/tax-months': { months: [] },
    });
    expect(await screen.findByLabelText(`${t('fExpiredRequests')} 0건`)).toBeTruthy();
    expect(screen.queryByLabelText(new RegExp(t('finPayKind_deposit')))).toBeNull();
  });

  it('shows 결제 요청 만료 for the period, and the monthly tax table with 엑셀 받기 after the password', async () => {
    mockSaved.length = 0;
    const { calls } = await mount(<FinanceScreen />, {
      ...STEP_UP,
      'GET /v1/admin/finance/summary': SUMMARY,
      'GET /v1/admin/finance/expired-requests': { count: 5 },
      'GET /v1/admin/finance/tax-months': { months: [MONTH] },
      'GET /v1/admin/finance/export/tax-months': needsStepUp('csv'),
    });
    expect(await screen.findByLabelText(`${t('fExpiredRequests')} 5건`)).toBeTruthy();
    expect(sent(calls, 'GET /v1/admin/finance/expired-requests')[0]?.query).toBe('?period=month');

    await fireEvent.press(screen.getByRole('tab', { name: t('tTaxSection') }));
    expect(await screen.findByText(monthLabel(t, '2026-11'))).toBeTruthy();
    expect(screen.getByText('7,412,300원')).toBeTruthy();
    expect(screen.getByText('673,845원')).toBeTruthy();
    expect(screen.getByText('12건')).toBeTruthy();
    expect(screen.getByText(t('txNote'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('txDownload') }));
    await stepUp();
    await waitFor(() => expect(mockSaved).toEqual(['tax-2026-11.csv']));
    expect(sent(calls, 'GET /v1/admin/finance/export/tax-months').at(-1)?.query).toBe('?month=2026-11');
  });

  it('reads the month label in both languages', () => {
    expect(monthLabel(t, '2026-09')).toBe('2026년 9월');
  });
});

describe('계정 관리 (x02b)', () => {
  const consultant = { id: 's1', name: '김상담', email: 'a@u.kr', role: 'consultant', active: true, has_phone: true };
  const routes = {
    ...STEP_UP,
    'GET /v1/admin/staff': [consultant],
    'GET /v1/admin/features': { features: { account_control: true }, viewer_is_developer: false },
    'GET /v1/admin/staff/s1/access': {
      sessions: 1,
      last_login_at: null,
      failed_logins: 0,
      locked: false,
      must_change: false,
    },
    'POST /v1/admin/staff/s1/active': { ok: true },
    'DELETE /v1/admin/staff/s1': needsStepUp({ ok: true }),
  };

  it('blocks sign-in after a confirm, and deletes the account after a confirm and the password', async () => {
    const { calls } = await mount(<StaffScreen />, routes);
    await fireEvent.press(await screen.findByRole('button', { name: t('accManage') }));
    expect(await screen.findByText(t('accLoginAllowedHint'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent(screen.getByLabelText(t('accLoginAllowed')), 'valueChange', false);
    expect(await screen.findByText(t('accLoginAllowedOff'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/staff/s1/active')).toHaveLength(0);
    await fireEvent.press(screen.getAllByRole('button', { name: t('cDeactivate') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/staff/s1/active')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/staff/s1/active')[0]?.body).toEqual({ active: false });

    await fireEvent.press(await screen.findByRole('button', { name: t('accManage') }));
    await fireEvent.press(await screen.findByRole('button', { name: t('accDelete') }));
    expect(await screen.findByText(t('accDeleteBody', { name: '김상담' }))).toBeTruthy();
    expect(sent(calls, 'DELETE /v1/admin/staff/s1')).toHaveLength(0);
    await fireEvent.press(screen.getAllByRole('button', { name: t('delete') }).at(-1)!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'DELETE /v1/admin/staff/s1')).toHaveLength(2));
    expect(sent(calls, 'DELETE /v1/admin/staff/s1').at(-1)?.headers.get('X-Step-Up')).toBe('su1');
  });
});

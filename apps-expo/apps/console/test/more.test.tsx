import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { FakeCall } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import AccountScreen from '../src/screens/account';
import AuditScreen from '../src/screens/audit';
import CustomersScreen from '../src/screens/customers';
import MarketingScreen from '../src/screens/marketing';
import NotifyScreen from '../src/screens/notify';
import OpsScreen from '../src/screens/ops';
import PrivacyScreen from '../src/screens/privacy';
import RulesScreen from '../src/screens/rules';
import SettingsScreen, { SETUP_RESULTS } from '../src/screens/settings';
import StaffScreen from '../src/screens/staff';
import { fail, mount, needsStepUp, sent, STEP_UP, t } from './harness';

const mockSaveBlob = jest.fn();
// Multi-step screen flows: generous on the slow shared build disk, where the first test also pays the warm-up.
jest.setTimeout(30_000);

const mockPush = jest.fn();
jest.mock('expo-router', () => ({
  useLocalSearchParams: () => ({}),
  router: { push: (href: string) => mockPush(href), replace: jest.fn(), back: jest.fn() },
}));
jest.mock('../src/files', () => ({
  pickFile: async () => new Blob(['png'], { type: 'image/png' }),
  saveBlob: (blob: Blob, name: string) => mockSaveBlob(blob, name),
}));

/** Answers the password dialog with the right password. */
async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('쿠폰 · 콘텐츠', () => {
  it('lists coupon kinds, makes one given by hand, turns one off, and lists and edits posts on the 콘텐츠 tab', async () => {
    const { calls } = await mount(<MarketingScreen />, {
      'GET /v1/admin/services': [{ code: 'sofa', pricing: { type: 'quote' } }],
      'GET /v1/admin/coupon-kinds': [
        {
          id: 'k1',
          name: '가입 축하 쿠폰',
          amount: 5000,
          service_code: null,
          moment: 'signup',
          expires_on: '2026-12-31',
          valid_days: null,
          active: true,
          given: 380,
          used: 214,
        },
        {
          id: 'k2',
          name: '후기 감사 쿠폰',
          amount: 3000,
          service_code: null,
          moment: 'review',
          expires_on: null,
          valid_days: 60,
          active: true,
          given: 67,
          used: 41,
        },
      ],
      'POST /v1/admin/coupon-kinds': { id: 'k3', issued: 2 },
      'PUT /v1/admin/coupon-kinds/k1': { id: 'k1', issued: 0 },
      'GET /v1/admin/content': [
        { id: 'c1', kind: 'faq', title: { ko: '가격은 언제 확정되나요?' }, created_at: '2026-11-02T03:00:00Z' },
        { id: 'c2', kind: 'banner', title: { ko: '배너 한 장' } },
      ],
      'PUT /v1/admin/content/c1': {},
    });
    // x07: 할인 · 주는 때 · 기한 · 쓴 수 / 준 수.
    expect(await screen.findByText('가입 축하 쿠폰')).toBeTruthy();
    expect(screen.getByText(t('v9MomentSignup'))).toBeTruthy();
    expect(screen.getByText('12월 31일')).toBeTruthy();
    expect(screen.getByText('214 / 380')).toBeTruthy();
    expect(screen.getByText(t('v9UntilDays', { n: 60 }))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: `+ ${t('v9NewCoupon')}` }));
    await fireEvent.press(await screen.findByRole('button', { name: t('v9Create') }));
    expect(await screen.findByText(t('cInvalidValue'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('v9CouponName')), '첫 예약 할인');
    await fireEvent.changeText(screen.getByLabelText(t('v9CouponAmount')), '5000');
    await fireEvent.press(screen.getByRole('button', { name: t('v9MomentManual') }));
    await fireEvent.changeText(await screen.findByLabelText(t('cCouponPhones')), '010-1234-5678\n01099998888');
    await fireEvent.press(await screen.findByRole('button', { name: t('svc_sofa') }));
    await fireEvent.press(screen.getByRole('button', { name: t('v9Create') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/coupon-kinds')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/coupon-kinds')[0]?.body).toEqual({
      name: '첫 예약 할인',
      amount: 5000,
      service_code: 'sofa',
      moment: 'manual',
      expires_on: null,
      valid_days: null,
      active: true,
      phones: ['01012345678', '01099998888'],
      all_customers: false,
    });
    expect(await screen.findByText(t('cIssued', { n: 2 }))).toBeTruthy();

    // x07a from a row: the values are filled and the title is the coupon name; 꺼 두면 nobody gets it any more.
    await fireEvent.press(screen.getByRole('button', { name: '가입 축하 쿠폰' }));
    expect(await screen.findByDisplayValue('2026-12-31')).toBeTruthy();
    await fireEvent(screen.getByLabelText(t('v9CouponGiving')), 'valueChange', false);
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/coupon-kinds/k1')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/coupon-kinds/k1')[0]?.body).toMatchObject({
      moment: 'signup',
      active: false,
      phones: [],
    });

    await fireEvent.press(screen.getByRole('tab', { name: t('cContent') }));
    expect(await screen.findByText('가격은 언제 확정되나요?')).toBeTruthy();
    expect(screen.getByText(t('v9KindFaq'))).toBeTruthy();
    expect(screen.getByText('11월 2일')).toBeTruthy();
    expect(screen.queryByText('배너 한 장')).toBeNull();
    await fireEvent(screen.getByLabelText(`가격은 언제 확정되나요? ${t('v9ColShown')}`), 'valueChange', false);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/content/c1')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/content/c1')[0]?.body).toMatchObject({ kind: 'faq', active: false });
    await fireEvent.press(screen.getByRole('button', { name: `+ ${t('v9NewPost')}` }));
    expect(await screen.findByText(t('v9PostBody'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('v9KindTip') }));
    await fireEvent.press(screen.getByRole('button', { name: t('cancel') }));
  });
});

describe('고객', () => {
  it('pages customers and searches by name or phone', async () => {
    const { calls } = await mount(<CustomersScreen />, {
      'GET /v1/admin/customers': (c: FakeCall) =>
        c.query.includes('q=')
          ? { body: [] }
          : {
              body: [
                { id: 'u1', name: '김고객', phone: '01012345678', bookings: 3, created_at: '2026-11-02T00:00:00Z' },
              ],
              headers: { 'X-Next-Cursor': 'n2' },
            },
    });
    expect(await screen.findByText('김고객')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('cBookingsCount', { n: 3 }))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('loadMore') }));
    await waitFor(() =>
      expect(sent(calls, 'GET /v1/admin/customers').some((c) => c.query.includes('cursor=n2'))).toBe(true),
    );
    await fireEvent.changeText(screen.getByLabelText(t('cCustomerSearch')), '박');
    await fireEvent(screen.getByLabelText(t('cCustomerSearch')), 'submitEditing');
    expect(await screen.findByText(t('cNoResults'))).toBeTruthy();
  });

  it('opens a customer: phone, join date and their bookings, each to 예약 상세', async () => {
    const { calls } = await mount(<CustomersScreen />, {
      'GET /v1/admin/customers': [
        { id: 'u1', name: '윤태윤', phone: '01000000007', bookings: 1, created_at: '2026-08-05T01:00:00Z' },
      ],
      'GET /v1/admin/bookings': [
        {
          id: 'b1',
          number: 'BK2611-00012',
          service_code: 'move_in',
          status: 0,
          visit_date: '2026-11-25',
          start_hour: 9,
          estimate: 420000,
        },
      ],
    });
    await fireEvent.press(await screen.findByText('윤태윤'));
    expect(await screen.findByText(t('v9CustomerDetail'))).toBeTruthy();
    expect(screen.getByText('2026년 8월 5일')).toBeTruthy();
    expect(await screen.findByText(t('v9BookingsN', { n: 1 }))).toBeTruthy();
    expect(screen.getByText(t('v9Estimated', { amount: '420,000원' }))).toBeTruthy();
    expect(screen.getByText(t('v9Wished', { day: '11월 25일' }))).toBeTruthy();
    expect(sent(calls, 'GET /v1/admin/bookings')[0]?.query).toContain('q=01000000007');
    expectAccessiblePressables();
    await fireEvent.press(screen.getByText(`BK2611-00012 · ${t('svc_move_in')}`));
    expect(mockPush).toHaveBeenCalledWith('/schedule?booking=b1');
    await fireEvent.press(screen.getByRole('button', { name: `‹ ${t('back')}` }));
    expect(await screen.findByLabelText(t('cCustomerSearch'))).toBeTruthy();
  });
});

describe('직원', () => {
  const staff = [
    {
      id: 'me',
      name: '사장',
      email: 'owner@u.kr',
      role: 'admin',
      active: true,
      is_owner: true,
      rank: 'developer',
      has_phone: true,
    },
    { id: 's1', name: '김상담', email: 'a@u.kr', role: 'consultant', active: true, has_phone: false },
    { id: 's2', name: '이초대', email: 'b@u.kr', role: 'consultant', active: false, invited: true, has_phone: true },
    { id: 's3', name: '박휴직', email: 'c@u.kr', role: 'admin', active: false, has_phone: true },
  ];

  it('invites with a code to hand over, resets with a phone, and switches staff off and on', async () => {
    const { calls } = await mount(<StaffScreen />, {
      'GET /v1/admin/staff': staff,
      'POST /v1/admin/staff/invite': { code: '482913' },
      'POST /v1/admin/staff/s1/password-reset': {},
      'POST /v1/admin/staff/s1/active': {},
      'POST /v1/admin/staff/s3/active': {},
    });
    expect(await screen.findByText('김상담')).toBeTruthy();
    expectAccessiblePressables();
    // Design x02: the role is faint text beside the name, the email on its own line, no status colour.
    expect(screen.getByText('a@u.kr')).toBeTruthy();
    expect(screen.getByText(`${t('cRoleConsultant')} · ${t('cStaffInvitePending')}`)).toBeTruthy();
    expect(screen.getByText(`${t('cRoleAdmin')} · ${t('cStaffInactive')}`)).toBeTruthy();
    // The developer's account reads only "개발자 · 최고 관리자": no owner or admin tag.
    expect(screen.getByText(t('cRoleDeveloper'))).toBeTruthy();
    expect(screen.queryByText(`${t('oaOwnerBadge')} · ${t('cRoleAdmin')}`)).toBeNull();

    await fireEvent.press(screen.getAllByRole('button', { name: t('cStaffInvite') })[0]!);
    await fireEvent.press(screen.getByRole('button', { name: t('v9InviteSend') }));
    expect(await screen.findByText(t('cInvalidValue'))).toBeTruthy();
    expect(screen.getByText(t('v9RoleAdminHint'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cName')), '최신입');
    await fireEvent.changeText(screen.getByLabelText(t('cEmail')), 'new@u.kr');
    await fireEvent.changeText(screen.getByLabelText(t('cStaffPhone')), '010-5555-6666');
    await fireEvent.press(screen.getByRole('radio', { name: t('cRoleAdmin') }));
    await fireEvent.press(screen.getByRole('button', { name: t('cStaffChannelCopy') }));
    await fireEvent.press(screen.getByRole('button', { name: t('v9InviteSend') }));
    expect(await screen.findByText('482913')).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/staff/invite')[0]?.body).toEqual({
      name: '최신입',
      email: 'new@u.kr',
      phone: '01055556666',
      role: 'admin',
      channel: 'copy',
    });
    await fireEvent.press(screen.getByRole('button', { name: t('ok') }));
    // Gone once faded: the one-time code does not stay behind in the closed dialog.
    await waitFor(() => expect(screen.queryByText('482913', { includeHiddenElements: true })).toBeNull());

    // The developer's own row offers nothing until the switches say the viewer is the developer (none here).
    await fireEvent.press(screen.getAllByRole('button', { name: t('cStaffReset') })[0]!);
    expect(screen.getByText(t('cStaffPhoneNeeded'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('cStaffSendCode') }));
    expect(await screen.findByText(t('cInvalidValue'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cStaffPhone')), '01077778888');
    await fireEvent.press(screen.getByRole('button', { name: t('cStaffSendCode') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/staff/s1/password-reset')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/staff/s1/password-reset')[0]?.body).toEqual({
      channel: 'sms',
      phone: '01077778888',
    });
    expect(await screen.findByText(t('cStaffSentSms'))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('cDeactivate') }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('cDeactivate') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/staff/s1/active')[0]?.body).toEqual({ active: false }));
    await fireEvent.press(screen.getByRole('button', { name: t('cActivate') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/staff/s3/active')[0]?.body).toEqual({ active: true }));
  });
});

describe('개발자만', () => {
  const locked = { features: {}, viewer_is_developer: false };

  it('shows admin rows without codes or switches to an admin who is not the developer', async () => {
    await mount(<StaffScreen />, {
      'GET /v1/admin/features': locked,
      'GET /v1/admin/staff': [
        { id: 'd1', name: '개발자', email: 'd@u.kr', role: 'admin', active: true, is_owner: true, rank: 'developer' },
        { id: 'a2', name: '다른관리자', email: 'x@u.kr', role: 'admin', active: true, has_phone: true },
        { id: 's1', name: '김상담', email: 'a@u.kr', role: 'consultant', active: true, has_phone: true },
      ],
    });
    expect(await screen.findByText('다른관리자')).toBeTruthy();
    expectAccessiblePressables();
    await waitFor(() => expect(screen.getAllByRole('button', { name: t('cDeactivate') })).toHaveLength(1));
    expect(screen.getAllByRole('button', { name: t('cStaffReset') })).toHaveLength(1);
  });

  it('keeps integration keys read-only for an admin who is not the developer', async () => {
    await mount(<SettingsScreen />, {
      'GET /v1/admin/features': locked,
      'GET /v1/admin/setup': {
        business: {},
        integrations: [
          {
            code: 'juso',
            configured: true,
            source: 'console',
            fields: [{ name: 'confm_key', kind: 'secret', set: true }],
          },
        ],
      },
      'GET /v1/admin/payment-methods': [],
    });
    expect((await screen.findAllByText(t('cDevOnly'))).length).toBeGreaterThan(1);
    expect(screen.queryByRole('button', { name: t('cSetupTest') })).toBeNull();
    expect(screen.queryByRole('button', { name: t('cSetupClear') })).toBeNull();
  });

  it('keeps alert settings read-only for an admin who is not the developer', async () => {
    const { calls } = await mount(<OpsScreen />, {
      'GET /v1/admin/features': locked,
      'GET /v1/admin/ops/alerts': {
        prefs: { rules: {}, quiet_start: 22, quiet_end: 8, alert_phone: '' },
        default_phone: '0212345678',
      },
    });
    expect(await screen.findByLabelText(t('oQuietFrom'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getAllByText(t('cDevOnly')).length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: t('oSave') })).toBeNull();
    expect(sent(calls, 'PUT /v1/admin/ops/alerts')).toHaveLength(0);
  });

  it('lets the developer switch features with the password, and offers no switch for the lock itself', async () => {
    const { calls } = await mount(<OpsScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: { staff_mfa: false }, viewer_is_developer: true },
      'PUT /v1/admin/features/staff_mfa': needsStepUp({ features: { staff_mfa: true } }),
      'GET /v1/admin/config': { flags: {}, maintenance: { on: false, message: '' } },
    });
    await fireEvent(await screen.findByLabelText(t('mfDevSwitch')), 'valueChange', true);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/features/staff_mfa')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/features/staff_mfa')[1]?.body).toEqual({ on: true });
    expect(screen.queryByText('개발자 보호')).toBeNull();
  });

  it("offers the developer the console apps' passkey switch", async () => {
    const { calls } = await mount(<OpsScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: {}, viewer_is_developer: true },
      'PUT /v1/admin/features/native_passkeys': needsStepUp({ features: { native_passkeys: true } }),
      'GET /v1/admin/config': { flags: {}, maintenance: { on: false, message: '' } },
    });
    await fireEvent(await screen.findByLabelText(t('npkSwitch')), 'valueChange', true);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/features/native_passkeys')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/features/native_passkeys')[1]?.body).toEqual({ on: true });
  });

  it("keeps the console apps' signing keys apart from app links, one fingerprint per line", async () => {
    const a = Array(32).fill('AB').join(':');
    const b = Array(32).fill('CD').join(':');
    const { calls } = await mount(<OpsScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: {}, viewer_is_developer: true },
      'GET /v1/admin/console-app-keys': { android_cert_sha256: [a] },
      'PUT /v1/admin/console-app-keys': needsStepUp({ android_cert_sha256: [a, b] }),
      'GET /v1/admin/config': { flags: {}, maintenance: { on: false, message: '' } },
    });
    const field = await screen.findByLabelText(t('npkKeysTitle'));
    expect(field.props.value).toBe(a);
    await fireEvent.changeText(field, `${a}\n ${b.toLowerCase()},\n`);
    await fireEvent.press(screen.getByRole('button', { name: t('npkKeysSave') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/console-app-keys')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/console-app-keys')[1]?.body).toEqual({
      android_cert_sha256: [a, b.toLowerCase()],
    });
  });

  it('keeps feature switches and maintenance read-only for an admin', async () => {
    await mount(<OpsScreen />, {
      'GET /v1/admin/features': locked,
      'GET /v1/admin/config': { flags: {}, maintenance: { on: false, message: '' } },
    });
    expect(await screen.findByText(t('cDevOnly'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText(t('devGuardTitle'))).toBeNull();
  });
});

describe('내 계정', () => {
  const routes = (account: Record<string, unknown>) => ({
    ...STEP_UP,
    'GET /v1/admin/me/account': account,
    'GET /v1/admin/staff': [
      { id: 'me', name: '사장', role: 'admin', active: true, is_owner: true },
      { id: 'a2', name: '관리자', email: 'm@u.kr', role: 'admin', active: true },
    ],
    'POST /v1/admin/me/password': fail(401, 'unauthorized'),
    'PUT /v1/admin/me/alert-phone': needsStepUp(),
    'POST /v1/admin/me/sign-out-all': needsStepUp(),
    'POST /v1/admin/owner/transfer': needsStepUp(),
    'POST /v1/auth/logout': {},
  });

  it('owner: alert phone and handover ask for the password again; sign out everywhere signs this device out', async () => {
    const { api, calls } = await mount(
      <AccountScreen />,
      routes({
        id: 'me',
        is_owner: true,
        owner_exists: true,
        rank: 'developer',
        active_sessions: 2,
        alert_phone_masked: '010-****-5678',
      }),
    );
    expect(await screen.findByText('010-****-5678')).toBeTruthy();
    // 내 계정 names the developer from the server's rank, never with the owner tag.
    expect(screen.getByText(t('cRoleDeveloper'))).toBeTruthy();
    expect(screen.queryByText(t('oaOwnerBadge'))).toBeNull();
    expectAccessiblePressables();

    await fireEvent.changeText(screen.getByLabelText(t('oaCurrentPassword')), 'old');
    await fireEvent.changeText(screen.getByLabelText(t('oaNewPassword')), 'short');
    await fireEvent.press(screen.getByRole('button', { name: t('oaPassword') }));
    expect(await screen.findByText(t('cWeakPassword'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('oaNewPassword')), 'a-long-new-password');
    await fireEvent.press(screen.getByRole('button', { name: t('oaPassword') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/me/password')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/me/password')[0]?.body).toEqual({
      current_password: 'old',
      new_password: 'a-long-new-password',
    });

    await fireEvent.changeText(screen.getByLabelText(t('oaChangePhone')), '010-2222-3333');
    await fireEvent.press(screen.getByRole('button', { name: t('oaChangePhone') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/me/alert-phone')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/me/alert-phone')[1]?.body).toEqual({ phone: '01022223333' });

    await fireEvent.press(await screen.findByRole('button', { name: /관리자 · m@u\.kr/ }));
    await fireEvent.changeText(screen.getByLabelText(t('oaTransferConfirm')), ' M@u.kr ');
    await fireEvent.press(screen.getAllByRole('button', { name: t('oaTransfer') })[0]!);
    await fireEvent.press(screen.getByRole('button', { name: t('oaContinue') }));
    await waitFor(() =>
      expect(sent(calls, 'POST /v1/admin/owner/transfer').at(-1)?.body).toEqual({ to: 'a2', confirm: 'M@u.kr' }),
    );

    await fireEvent.press(screen.getAllByRole('button', { name: t('oaSignOutAll') })[0]!);
    await fireEvent.press(screen.getAllByRole('button', { name: t('oaSignOutAll') }).at(-1)!);
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(false));
    expect(sent(calls, 'POST /v1/admin/me/sign-out-all').at(-1)?.headers.get('X-Step-Up')).toBe('su1');
  });

  it('offers no way to claim the developer role, even with no developer yet', async () => {
    await mount(<AccountScreen />, routes({ id: 'me', is_owner: false, owner_exists: false }));
    expect((await screen.findAllByText(t('oaPassword'))).length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: /소유자 되기/ })).toBeNull();
    expect(screen.queryByText(t('oaTransfer'))).toBeNull();
  });
});

describe('설정', () => {
  const toss = {
    code: 'tosspayments',
    configured: true,
    source: 'console',
    mode: 'test',
    fields: [
      { name: 'client_key', kind: 'text', required: true, set: true, preview: 'test_ck_…1234' },
      { name: 'secret_key', kind: 'secret', required: true, set: true, preview: '…abcd' },
      { name: 'billing_client_key', kind: 'text', required: false },
      { name: 'active', kind: 'toggle', set: true, preview: true },
    ],
  };
  const routes = () => ({
    ...STEP_UP,
    'GET /v1/admin/setup': {
      dev_mode: true,
      business: { name: '우집사', primary_color: '#2F6BE3', company: { ceo: '대표' }, kakao_channel_url: 'https://pf' },
      integrations: [
        toss,
        { code: 'portone', configured: false, fields: [] },
        {
          code: 'juso',
          configured: false,
          locked: false,
          fields: [{ name: 'confm_key', kind: 'secret', required: true }],
        },
      ],
      toss_payments_webhook_url: 'https://api.test/v1/webhooks/toss',
      review_account: { phone: '01000000000', expires_at: '2026-12-10T00:00:00Z' },
    },
    'PUT /v1/admin/setup/business': {},
    'PUT /v1/admin/setup/tosspayments': needsStepUp(),
    'POST /v1/admin/setup/tosspayments/test': { ok: false, code: 'invalid_key' },
    'DELETE /v1/admin/setup/tosspayments': {},
    'GET /v1/admin/payment-methods': [
      { code: 'card', enabled: true },
      { code: 'kakaopay', enabled: false, configured: false },
      { code: 'card_billing', enabled: false },
    ],
    'PUT /v1/admin/payment-methods': {},
    'PUT /v1/admin/setup/review': fail(409, 'phone_in_use'),
    'DELETE /v1/admin/setup/review': {},
    'POST /v1/uploads': { url: 'https://img.test/logo.png' },
  });

  it('saves the business with the fill colour and a logo, keeping fields the form does not show', async () => {
    const { calls } = await mount(<SettingsScreen />, routes());
    expect(await screen.findByText(t('cSetupDevMode'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText(t('cIntPortone'))).toBeNull();
    await fireEvent.changeText(screen.getByLabelText(t('cSetupColor')), 'teal');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupSave') })[0]!);
    expect(await screen.findByText(t('cInvalidValue'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cSetupColor')), '#00bcd4');
    expect(screen.getByText(t('cSetupColorTextHard'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cSetupColor')), '#bf360c');
    expect(screen.queryByText(t('cSetupColorTextHard'))).toBeNull();
    await fireEvent.changeText(screen.getByLabelText(t('cSetupFill')), '#7a7a7a');
    expect(screen.getByText(t('cSetupFillHard'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cSetupFill')), '#2f6be3');
    await fireEvent.press(screen.getByRole('button', { name: t('cSetupLogo') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/uploads')).toHaveLength(1));
    expect(await screen.findByLabelText(t('cSetupLogo'))).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupSave') })[0]!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/setup/business')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/setup/business')[0]?.body).toMatchObject({
      name: '우집사',
      primary_color: '#BF360C',
      fill_color: '#2F6BE3',
      logo_url: 'https://img.test/logo.png',
      kakao_channel_url: 'https://pf',
      company: { ceo: '대표' },
    });
  });

  it('Toss card: checks key shapes, saves through the password step-up, tests and disconnects', async () => {
    const { calls } = await mount(<SettingsScreen />, routes());
    expect(await screen.findByText('https://api.test/v1/webhooks/toss')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByLabelText(/billing/)).toBeNull();
    await fireEvent.changeText(
      screen.getByLabelText(new RegExp(t('setupField_client_key').replace(/[()]/g, '.'))),
      'test_gck_1',
    );
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupSave') })[1]!);
    // The toast and the card both say it; the card keeps it.
    expect((await screen.findAllByText(t('err_invalid_client_key'))).length).toBeGreaterThan(0);
    await fireEvent.changeText(
      screen.getByLabelText(new RegExp(t('setupField_client_key').replace(/[()]/g, '.'))),
      'test_ck_new',
    );
    await fireEvent(screen.getByLabelText(new RegExp(t('setupField_active'))), 'valueChange', false);
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupSave') })[1]!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/setup/tosspayments')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/setup/tosspayments')[1]?.body).toEqual({
      client_key: 'test_ck_new',
      active: false,
    });

    await fireEvent.press(screen.getByRole('button', { name: t('cSetupTest') }));
    expect(await screen.findByText(t('cSetupInvalidKey'))).toBeTruthy();
    // Buttons named 연결 해제: the Toss card's, its confirm dialog's, then the review account's.
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupClear') })[0]!);
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupClear') })[1]!);
    await waitFor(() => expect(sent(calls, 'DELETE /v1/admin/setup/tosspayments')).toHaveLength(1));
  });

  const secretField = () => screen.getByLabelText(new RegExp(t('setupField_secret_key').replace(/[()]/g, '.')));
  const mountToss = (card: object, put: unknown) => {
    const base = routes();
    return mount(<SettingsScreen />, {
      ...base,
      'GET /v1/admin/setup': { ...base['GET /v1/admin/setup'], integrations: [{ ...toss, ...card }] },
      'PUT /v1/admin/setup/tosspayments': put,
    });
  };

  it('Toss card: a locked card says to unlock first next to Save once the owner types', async () => {
    await mountToss({ locked: true }, {});
    expect(await screen.findByText('https://api.test/v1/webhooks/toss')).toBeTruthy();
    expect(screen.queryByText(t('cSetupUnlockFirst'))).toBeNull();
    await fireEvent.changeText(secretField(), 'live_sk_typed');
    expect(await screen.findByText(t('cSetupUnlockFirst'))).toBeTruthy();
    expect(screen.getAllByRole('button', { name: t('cSetupSave') })[1]?.props.accessibilityState).toMatchObject({
      disabled: true,
    });
  });

  it('Toss card: a refused save stays on the card as text', async () => {
    await mountToss({}, fail(409, 'gateway_account_changed'));
    expect(await screen.findByText('https://api.test/v1/webhooks/toss')).toBeTruthy();
    await fireEvent.changeText(secretField(), 'live_sk_other');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupSave') })[1]!);
    await waitFor(() => expect(screen.getAllByText(t('err_gateway_account_changed')).length).toBeGreaterThan(0));
    // The toast goes; the card keeps the reason.
    await waitFor(() => expect(screen.getAllByText(t('err_gateway_account_changed'))).toHaveLength(1), {
      timeout: 8000,
    });
  });

  it('Toss card: test to live keys clears the hidden test billing keys and shows Live at once', async () => {
    const billing = [
      { name: 'billing_client_key', kind: 'text', required: false, set: true, preview: 'test_ck_…b' },
      { name: 'billing_secret_key', kind: 'secret', required: false, set: true, preview: '••••' },
    ];
    const { calls } = await mountToss({ fields: [...toss.fields.slice(0, 2), ...billing] }, { ...toss, mode: 'live' });
    expect(await screen.findByText(t('cSetupModeTest'))).toBeTruthy();
    await fireEvent.changeText(secretField(), 'live_sk_new');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSetupSave') })[1]!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/setup/tosspayments')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/setup/tosspayments')[0]?.body).toEqual({
      secret_key: 'live_sk_new',
      billing_client_key: null,
      billing_secret_key: null,
    });
    expect(await screen.findByText(t('cSetupModeLive'))).toBeTruthy();
  });

  it('Solapi card: names the cause, shows the server IP for the allow-list and resends failed texts once it passes', async () => {
    const base = routes();
    const solapi = {
      code: 'solapi',
      configured: true,
      locked: true,
      fields: [{ name: 'sender', kind: 'text', required: true, set: true, preview: '…5678' }],
    };
    const answer = {
      ok: true,
      code: 'connected',
      egress_ip: '203.0.113.7',
      balance: 12000,
      dead_letters: 2,
      retried: 2,
      last_send_error: { code: 'Forbidden', message: '발송은 API Key 에 직접 지정한 IP 에서만 할 수 있습니다.' },
    };
    const { calls } = await mount(<SettingsScreen />, {
      ...base,
      'GET /v1/admin/setup': { ...base['GET /v1/admin/setup'], integrations: [solapi] },
      'POST /v1/admin/setup/solapi/test': answer,
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('cSetupTest') }));
    expect(await screen.findByText(t('cSetupSmsEgressIp', { ip: '203.0.113.7' }))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('cSetupSmsLastFail', { reason: answer.last_send_error.message }))).toBeTruthy();
    expect(screen.getByText(t('cSetupSmsDeadLetters', { count: 2 }))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/setup/solapi/test')[0]?.body).toBeUndefined();
    await fireEvent.press(screen.getByRole('button', { name: t('cSetupSmsRetry') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/setup/solapi/test')).toHaveLength(2));
    expect(sent(calls, 'POST /v1/admin/setup/solapi/test')[1]?.body).toEqual({ retry_dead_letters: true });
    expect(await screen.findByText(t('cSetupSmsRetried', { count: 2 }))).toBeTruthy();
  });

  const solapiCard = {
    code: 'solapi',
    configured: true,
    locked: true,
    fields: [{ name: 'sender', kind: 'text', required: true, set: true, preview: '…5678' }],
  };
  const mountSolapi = (answer: object) => {
    const base = routes();
    return mount(<SettingsScreen />, {
      ...base,
      'GET /v1/admin/setup': { ...base['GET /v1/admin/setup'], integrations: [solapiCard] },
      'POST /v1/admin/setup/solapi/test': answer,
    });
  };

  it('Solapi card: an old IP refusal only hints, a missing IP and a bare code read in Korean, and nothing resent toasts nothing', async () => {
    const { calls } = await mountSolapi({
      ok: true,
      code: 'connected',
      hint: 'ip_not_allowed',
      egress_ip: null,
      dead_letters: 1,
      retried: 0,
      last_send_error: { code: 'unreachable', message: null },
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('cSetupTest') }));
    expect(await screen.findByText(t('cSetupSmsIpHint'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('cSetupSmsEgressIpUnknown'))).toBeTruthy();
    expect(screen.getByText(t('cSetupSmsLastFail', { reason: t('cSetupUnreachable') }))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('cSetupSmsRetry') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/setup/solapi/test')).toHaveLength(2));
    expect(screen.queryByText(t('cSetupSmsRetried', { count: 0 }))).toBeNull();
  });

  it('Solapi card: a blocked sender number names its status and a bare provider code is labelled', async () => {
    await mountSolapi({
      ok: false,
      code: 'sender_unusable',
      sender_status: 'BLOCKED',
      egress_ip: '203.0.113.7',
      last_send_error: { code: 'http_502', message: null },
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('cSetupTest') }));
    expect(await screen.findByText(t('cSetupSmsSenderUnusable', { status: 'BLOCKED' }))).toBeTruthy();
    expectAccessiblePressables();
    expect(
      screen.getByText(t('cSetupSmsLastFail', { reason: t('cSetupSmsProviderCode', { code: 'http_502' }) })),
    ).toBeTruthy();
  });

  it('Solapi card: a key without the balance or sender-list permission passes and names the permission, never the copied value', async () => {
    await mountSolapi({
      ok: true,
      code: 'connected',
      egress_ip: '203.0.113.7',
      warnings: [
        { code: 'missing_permission', scope: 'cash:read' },
        { code: 'missing_permission', scope: 'senderid:read' },
      ],
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('cSetupTest') }));
    expect(await screen.findByText(t('cSetupSmsBalanceHidden'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('cSetupSmsMissingPermission', { scope: 'cash:read' }))).toBeTruthy();
    expect(screen.getByText(t('cSetupSmsSenderUnchecked'))).toBeTruthy();
    expect(screen.getByText(t('cSetupSmsMissingPermission', { scope: 'senderid:read' }))).toBeTruthy();
    expect(screen.queryByText(t('cSetupInvalidKey'))).toBeNull();
  });

  it('Solapi card: a missing permission that fails the check names the scope to add', async () => {
    await mountSolapi({ ok: false, code: 'missing_permission', scope: 'account:read', egress_ip: null });
    await fireEvent.press(await screen.findByRole('button', { name: t('cSetupTest') }));
    expect(await screen.findByText(t('cSetupSmsMissingPermission', { scope: 'account:read' }))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText(t('cSetupInvalidKey'))).toBeNull();
  });

  it('words each Solapi cause in Korean', () => {
    for (const c of [
      'ip_not_allowed',
      'missing_permission',
      'sender_not_registered',
      'sender_pending',
      'sender_unusable',
      'sender_check_failed',
      'low_balance',
    ])
      expect(SETUP_RESULTS[c]).toMatch(/^cSetupSms/);
  });

  it('switches payment methods (no saved cards in V1) and words a review phone already in use', async () => {
    const { calls } = await mount(<SettingsScreen />, routes());
    expect(await screen.findByLabelText(t('apMethodKakao'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByLabelText('card_billing')).toBeNull();
    expect(screen.getByText(t('cPayMethodNoKey'))).toBeTruthy();
    await fireEvent(screen.getByLabelText(t('apMethodKakao')), 'valueChange', true);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/payment-methods')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/payment-methods')[0]?.body).toEqual({ enabled: ['card', 'kakaopay'] });

    await fireEvent.press(screen.getByRole('button', { name: t('cReviewEnable') }));
    expect(await screen.findByText(t('cInvalidValue'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cReviewPhone')), '01011112222');
    await fireEvent.changeText(screen.getByLabelText(t('cReviewCode')), '123456');
    await fireEvent.press(screen.getByRole('button', { name: t('cReviewEnable') }));
    expect(await screen.findByText(t('cReviewPhoneInUse'))).toBeTruthy();
    expect(sent(calls, 'PUT /v1/admin/setup/review')[0]?.body).toEqual({ phone: '01011112222', code: '123456' });
  });
});

describe('운영 규칙', () => {
  it('switches a payment request to deposit first with its share in one save', async () => {
    const { calls } = await mount(<RulesScreen />, {
      'GET /v1/admin/settings/business': {
        group: 'business',
        items: [
          {
            key: 'deposit_mode',
            type: 'text',
            value: 'full',
            default: 'full',
            max_length: 16,
            choices: ['full', 'percent'],
            source: 'default',
          },
          { key: 'deposit_percent', type: 'int', value: 10, default: 10, min: 1, max: 100, source: 'default' },
        ],
      },
      'PUT /v1/admin/settings/business': {},
    });
    expect(await screen.findByText(t('ruleDepositMode'))).toBeTruthy();
    expect(screen.getByRole('button', { name: t('ruleChoice_full') })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('ruleChoice_percent') }));
    await fireEvent.changeText(screen.getByLabelText(t('ruleDepositPercent')), '20');
    await fireEvent.press(screen.getByRole('button', { name: t('rulesSave') }));
    await waitFor(() =>
      expect(sent(calls, 'PUT /v1/admin/settings/business')[0]?.body).toEqual({
        values: { deposit_mode: 'percent', deposit_percent: 20 },
      }),
    );
  });

  it('shows the V1 rules and saves only changed values in range', async () => {
    const { calls } = await mount(<RulesScreen />, {
      'GET /v1/admin/settings/business': {
        group: 'business',
        items: [
          { key: 'max_open_quote_requests', type: 'int', value: 3, default: 3, min: 1, max: 1000, source: 'default' },
          { key: 'review_report_threshold', type: 'int', value: 3, min: 1, max: 50, tighten: 'up', source: 'db' },
          { key: 'ai_chat_retention_days', type: 'int', value: 180 },
          { key: 'consult_first', type: 'bool', value: true },
          { key: 'payment_request_hours', type: 'int', value: 48, min: 1, max: 720, source: 'default' },
          { key: 'visit_hour_start', type: 'int', value: 8, min: 0, max: 23 },
          { key: 'visit_hour_end', type: 'int', value: 18, min: 0, max: 23 },
          { key: 'reconcile_interval_secs', type: 'int', value: 60, read_only: true },
        ],
      },
      'GET /v1/admin/settings/ops': {
        group: 'ops',
        items: [
          { key: 'maintenance_on', type: 'bool', value: false },
          { key: 'maintenance_message', type: 'text', value: '', max_length: 200 },
        ],
      },
      'GET /v1/admin/settings/cutover': {
        group: 'cutover',
        items: [{ key: 'feature.cutover.cleanus', type: 'bool', value: true, default: false, source: 'db' }],
      },
      'PUT /v1/admin/settings/business': {},
      'PUT /v1/admin/settings/ops': {},
      'PUT /v1/admin/settings/cutover': {},
    });
    const field = await screen.findByLabelText(t('ruleMaxOpenQuoteRequests'));
    // V1's booking rules are owner settings shown with their live values, not fixed text; consult-first stays on.
    expect(screen.getByLabelText(t('rulePaymentRequestHours')).props.value).toBe('48');
    expect(screen.getByLabelText(t('ruleVisitHourStart')).props.value).toBe('8');
    expect(screen.getByLabelText(t('ruleVisitHourEnd')).props.value).toBe('18');
    expect(screen.queryByText(/consult_first/)).toBeNull();
    expect(screen.queryByText(/ai_chat/)).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: t('rulesSave') }));
    expect(await screen.findByText(t('rulesNoChanges'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(field, '0');
    await fireEvent.press(screen.getByRole('button', { name: t('rulesSave') }));
    expect(await screen.findByText(`${t('ruleMaxOpenQuoteRequests')} · ${t('rulesRange')}`)).toBeTruthy();
    await fireEvent.changeText(field, '5');
    await fireEvent.press(screen.getByRole('button', { name: t('rulesSave') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/settings/business')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/settings/business')[0]?.body).toEqual({ values: { max_open_quote_requests: 5 } });
    await fireEvent.press(screen.getByRole('button', { name: t('rulesReset') }));
    await waitFor(() =>
      expect(sent(calls, 'PUT /v1/admin/settings/business').at(-1)?.body).toEqual({
        values: { review_report_threshold: null },
      }),
    );

    await fireEvent.press(screen.getByRole('button', { name: t('rulesGroupOps') }));
    await fireEvent(await screen.findByLabelText(t('ruleMaintenanceOn')), 'valueChange', true);
    await fireEvent.press(screen.getByRole('button', { name: t('rulesSave') }));
    await waitFor(() =>
      expect(sent(calls, 'PUT /v1/admin/settings/ops')[0]?.body).toEqual({ values: { maintenance_on: true } }),
    );

    // A switched-over system's emergency stop: turning its cutover off from the rules.
    await fireEvent.press(screen.getByRole('button', { name: t('rulesGroupCutover') }));
    await fireEvent(await screen.findByLabelText(t('ruleFeature.cutover.cleanus')), 'valueChange', false);
    await fireEvent.press(screen.getByRole('button', { name: t('rulesSave') }));
    await waitFor(() =>
      expect(sent(calls, 'PUT /v1/admin/settings/cutover')[0]?.body).toEqual({
        values: { 'feature.cutover.cleanus': false },
      }),
    );
  });
});

describe('알림 문구', () => {
  it('saves, previews and restores one language of an event', async () => {
    const item = {
      kind: 'booking_paid',
      label: '결제 완료',
      variables: ['service'],
      ko: { default: { title: '결제 완료', body: '{service} 결제가 끝났어요' }, custom: null },
      en: { default: { title: 'Paid', body: '{service} is paid' }, custom: { title: 'Paid!', body: 'Done' } },
    };
    const { calls } = await mount(<NotifyScreen />, {
      'GET /v1/admin/notify-templates': { items: [item] },
      'PUT /v1/admin/notify-templates/booking_paid/ko': fail(400, 'unknown_variable'),
      'POST /v1/admin/notify-templates/preview': { title: '결제 완료', body: '주방 청소 결제가 끝났어요' },
      'DELETE /v1/admin/notify-templates/booking_paid/en': {},
    });
    expect(await screen.findByText(t('ntVars', { names: '{service}' }))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('ntBodyField')), '{who} 결제');
    await fireEvent.press(screen.getByRole('button', { name: t('ntSave') }));
    expect(await screen.findByText(t('ntErrVar'))).toBeTruthy();
    expect(sent(calls, 'PUT /v1/admin/notify-templates/booking_paid/ko')[0]?.body).toEqual({
      title: '결제 완료',
      body: '{who} 결제',
    });
    await fireEvent.press(screen.getByRole('button', { name: t('ntPreview') }));
    expect(await screen.findByText('결제 완료\n주방 청소 결제가 끝났어요')).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('ntLangEn') }));
    expect(screen.getByDisplayValue('Paid!')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('ntRestore') }));
    await waitFor(() => expect(screen.getByDisplayValue('Paid')).toBeTruthy());
  });
});

describe('시스템 상태', () => {
  it('shows health, saves alert settings and maintenance mode, and lists app errors', async () => {
    const { calls } = await mount(<OpsScreen />, {
      'GET /v1/admin/ops/status': {
        level: 'red',
        version: '2.0.0',
        uptime_secs: 3720,
        db: { size_bytes: 1_048_576 },
        checks: [
          { key: 'db', level: 'green', value: 3 },
          { key: 'disk', level: 'red', value: 5 },
        ],
        jobs: [
          { job: 'reconciler', errors: 0 },
          { job: 'notify_outbox', stalled: true },
          { job: 'mystery', errors: 2 },
        ],
        integrations: [
          { code: 'solapi', configured: true, last_ok_at: '2026-11-26' },
          { code: 'juso', configured: false },
          { code: 'push', configured: true, last_fail_at: '2026-11-25', last_error: 'x' },
          { code: 'backup', configured: true },
        ],
      },
      'GET /v1/admin/ops/alerts': {
        prefs: { rules: { sms_failing: false }, quiet_start: 22, quiet_end: 8, alert_phone: '' },
        default_phone: '0212345678',
      },
      'PUT /v1/admin/ops/alerts': {},
      'GET /v1/admin/config': { flags: { chat: true }, maintenance: { on: false, message: '' } },
      'PUT /v1/admin/config': {},
      'GET /v1/admin/client-errors': {
        items: [{ message: 'TypeError: x', app: 'customer', version: '2.0.0', at: '2026-11-26' }],
      },
    });
    expect(await screen.findByText(t('oActDisk'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('oJobStalled'))).toBeTruthy();
    expect(screen.getByText('mystery')).toBeTruthy();
    expect(await screen.findByText('TypeError: x')).toBeTruthy();

    await fireEvent.changeText(await screen.findByLabelText(t('oQuietFrom')), '25');
    // 저장 buttons: alert settings first, then the feature switches.
    await fireEvent.press(screen.getAllByRole('button', { name: t('oSave') })[0]!);
    expect(await screen.findByText(t('oSaveFailed'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('oQuietFrom')), '23');
    await fireEvent(screen.getByLabelText(t('oRuleSms')), 'valueChange', true);
    await fireEvent.press(screen.getAllByRole('button', { name: t('oSave') })[0]!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/ops/alerts')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/ops/alerts')[0]?.body).toMatchObject({
      quiet_start: 23,
      quiet_end: 8,
      alert_phone: '',
      rules: { sms_failing: true },
    });

    await fireEvent(screen.getByLabelText(t('oMaintenance')), 'valueChange', true);
    await fireEvent.changeText(screen.getByLabelText(t('oMaintenanceMessage')), ' 점검 중이에요 ');
    await fireEvent.press(screen.getAllByRole('button', { name: t('save') })[1]!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/config')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/config')[0]?.body).toEqual({
      flags: { chat: true, booking: true, payments: true },
      maintenance: { on: true, message: '점검 중이에요' },
    });
    await fireEvent.press(screen.getByRole('button', { name: t('oRefresh') }));
  });
});

describe('활동 기록', () => {
  it('filters by who and what and opens a record', async () => {
    const { calls } = await mount(<AuditScreen />, {
      'GET /v1/admin/audit': (c: FakeCall) =>
        c.query.includes('actor_role=system')
          ? { body: [] }
          : {
              body: [
                {
                  id: 'a1',
                  action: 'staff.create',
                  actor_name: '사장',
                  actor_role: 'staff',
                  target: 's9',
                  data_text: '{"name":"김"}',
                  created_at: '2026-11-26T05:05:00Z',
                },
              ],
            },
    });
    await fireEvent.press(await screen.findByText(t('audActStaffCreate')));
    expect(await screen.findByText(`${t('audTarget')}: s9`)).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('{"name":"김"}')).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: t('audClose') }).at(-1)!);
    expect(sent(calls, 'GET /v1/admin/audit')[0]?.query).toMatch(/^\?from=\d{4}-\d{2}-\d{2}&to=/);
    await fireEvent.press(screen.getByRole('button', { name: `${t('audFilterWhat')}: ${t('audCatStaff')}` }));
    await fireEvent.press(screen.getByRole('button', { name: t('audPeriodAll') }));
    await fireEvent.press(screen.getByRole('button', { name: `${t('audFilterWho')}: ${t('audRoleSystem')}` }));
    expect(await screen.findByText(t('audEmpty'))).toBeTruthy();
    expect(sent(calls, 'GET /v1/admin/audit').at(-1)?.query).toBe('?actor_role=system&action=staff.');
  });
});

describe('탈퇴·개인정보 요청', () => {
  it('finds a customer by phone, exports a copy and deletes after the phone is typed again, both behind the step-up', async () => {
    const { calls } = await mount(<PrivacyScreen />, {
      ...STEP_UP,
      'GET /v1/admin/privacy/requests': [
        { id: 'r1', kind: 'export', status: 'done', staff_name: '사장', created_at: '2026-11-25T01:00:00Z' },
      ],
      'GET /v1/admin/privacy/customers': (c: FakeCall) =>
        c.query.includes('01012345678')
          ? { body: [{ id: 'u1', name: '김고객', phone: '01012345678', bookings: 2 }] }
          : { body: [] },
      'GET /v1/admin/privacy/customers/u1/export': needsStepUp({ rows: 1 }),
      'POST /v1/admin/privacy/customers/u1/delete': needsStepUp({ ok: true }),
    });
    expect(await screen.findByText(new RegExp(`^${t('prqKindExport')}`))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('prqPhone')), '010-0000-0000');
    await fireEvent.press(screen.getByRole('button', { name: t('prqFind') }));
    expect(await screen.findByText(t('prqNotFound'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('prqPhone')), '010-1234-5678');
    await fireEvent.press(screen.getByRole('button', { name: t('prqFind') }));
    expect(await screen.findByText('김고객 · 010-1234-5678')).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('prqExport') }));
    await stepUp();
    await waitFor(() => expect(mockSaveBlob).toHaveBeenCalledWith(expect.anything(), 'customer-u1.csv'));

    await fireEvent.press(screen.getByRole('button', { name: t('prqDelete') }));
    await fireEvent.changeText(screen.getByLabelText(t('prqPhoneAgain')), '01099999999');
    await fireEvent.press(screen.getAllByRole('button', { name: t('prqDelete') }).at(-1)!);
    expect(await screen.findByText(t('prqPhoneMismatch'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('prqPhoneAgain')), '010-1234-5678');
    await fireEvent.press(screen.getAllByRole('button', { name: t('prqDelete') }).at(-1)!);
    await waitFor(() => expect(screen.queryByText('김고객 · 010-1234-5678')).toBeNull());
    const del = sent(calls, 'POST /v1/admin/privacy/customers/u1/delete').at(-1);
    expect(del?.body).toEqual({ phone: '01012345678' });
    expect(del?.headers.get('Idempotency-Key')).toBeTruthy();
    expect(del?.headers.get('X-Step-Up')).toBe('su1');
  });

  it('tells a consultant that deletion is for admins', async () => {
    await mount(
      <PrivacyScreen />,
      {
        'GET /v1/admin/privacy/requests': [],
        'GET /v1/admin/privacy/customers': [{ id: 'u1', name: '', phone: '01012345678', bookings: 0 }],
      },
      'staff_consultant',
    );
    expect(await screen.findByText(t('prqLogEmpty'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('prqPhone')), '01012345678');
    await fireEvent.press(screen.getByRole('button', { name: t('prqFind') }));
    expect(await screen.findByText(t('prqDeleteAdminOnly'))).toBeTruthy();
  });
});

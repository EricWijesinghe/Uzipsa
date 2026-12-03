import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import StaffScreen from '../src/screens/staff';
import { accessLines } from '../src/screens/staff-access';
import { mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const consultant = { id: 's1', name: '김상담', email: 'a@u.kr', role: 'consultant', active: true, has_phone: true };
const admin = { id: 's2', name: '이관리', email: 'b@u.kr', role: 'admin', active: true, has_phone: true };
const access = {
  factors: { totp: false, passkeys: 0, recovery_left: 0 },
  sessions: 2,
  last_login_at: null,
  failed_logins: 3,
  locked: true,
  must_change: false,
  temp_expires_at: null,
  password_changed_at: null,
};
const TEMP = 'Abcd-2345-Efgh-6789';

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

const routes = (developer: boolean, on = true) => ({
  ...STEP_UP,
  'GET /v1/admin/staff': [consultant, admin],
  'GET /v1/admin/features': { features: { account_control: on }, viewer_is_developer: developer },
  'GET /v1/admin/staff/s1/access': access,
  'GET /v1/admin/staff/s2/access': access,
  'POST /v1/admin/staff/s1/temp-password': needsStepUp({ password: TEMP, expires_at: '2030-01-02T01:00:00Z' }),
  'POST /v1/admin/staff/s1/unlock': { ok: true },
  'POST /v1/admin/staff/s1/sessions/revoke': { ok: true },
  'POST /v1/admin/staff/s1/mfa/reset': needsStepUp({ ok: true }),
  'PUT /v1/admin/staff/s2/role': needsStepUp({ ok: true, changed: true }),
});

describe('유출된 비밀번호 (M10.3)', () => {
  it('leads the status lines while the account carries a breach mark', () => {
    expect(accessLines(t, { ...access, password_breached_at: '2030-01-01T00:00:00Z' }, 'ko')[0]).toBe(t('brBadge'));
    expect(accessLines(t, access, 'ko')).not.toContain(t('brBadge'));
  });
});

describe('계정 관리', () => {
  it('lets an admin manage a consultant only, and shows a temporary password once after the step-up', async () => {
    const { calls } = await mount(<StaffScreen />, routes(false));
    expect(await screen.findByText('김상담')).toBeTruthy();
    expectAccessiblePressables();
    // Admin rows are the developer's: one 계정 관리 button, on the consultant's card.
    await waitFor(() => expect(screen.getAllByRole('button', { name: t('accManage') })).toHaveLength(1));
    await fireEvent.press(screen.getByRole('button', { name: t('accManage') }));
    expect(await screen.findByText(t('accLocked'))).toBeTruthy();
    expect(screen.getByText(t('accSessions', { n: 2 }))).toBeTruthy();
    expect(screen.getByText(t('accNeverSignedIn'))).toBeTruthy();
    expect(screen.queryByRole('button', { name: t('accRole') })).toBeNull();
    expect(screen.getByRole('button', { name: t('mfReset') })).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('accUnlock') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/staff/s1/unlock')).toHaveLength(1));
    expect(await screen.findByText(t('cDone'))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('accTempIssue') }));
    expect(await screen.findByText(t('accTempConfirm'))).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: t('accTempIssue') }).at(-1)!);
    await stepUp();
    expect(await screen.findByText(TEMP)).toBeTruthy();
    expect(screen.getByText(t('accTempOnce'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/staff/s1/temp-password')).toHaveLength(2);
    expect(sent(calls, 'POST /v1/admin/staff/s1/temp-password').at(-1)?.headers.get('X-Step-Up')).toBe('su1');
    await fireEvent.press(screen.getByRole('button', { name: t('ok') }));
    await waitFor(() => expect(screen.queryByText(TEMP)).toBeNull());
  });

  it('gives the developer role changes and admin rows', async () => {
    const { calls } = await mount(<StaffScreen />, routes(true, false));
    expect(await screen.findByText('이관리')).toBeTruthy();
    expectAccessiblePressables();
    // Switch off: the developer still sees it (the switch's self-test runs through it).
    await waitFor(() => expect(screen.getAllByRole('button', { name: t('accManage') })).toHaveLength(2));
    await fireEvent.press(screen.getAllByRole('button', { name: t('accManage') })[1]!);
    await fireEvent.press(await screen.findByRole('button', { name: t('accRole') }));
    expect(await screen.findByText(t('accRoleBody', { role: t('cRoleConsultant') }))).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: t('accRole') }).at(-1)!);
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/staff/s2/role')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/staff/s2/role').at(-1)?.body).toEqual({ role: 'consultant' });
  });

  it('stays hidden from admins while the switch is off', async () => {
    const { calls } = await mount(<StaffScreen />, routes(false, false));
    expect(await screen.findByText('김상담')).toBeTruthy();
    expectAccessiblePressables();
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/features').length).toBeGreaterThan(0));
    expect(screen.queryByRole('button', { name: t('accManage') })).toBeNull();
  });
});

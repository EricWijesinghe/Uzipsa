import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import StaffScreen from '../src/screens/staff';
import { mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));
jest.mock('../src/files', () => ({ pickFile: async () => null, saveBlob: () => undefined }));

const consultant = { id: 's1', name: '김상담', email: 'a@u.kr', role: 'consultant', active: true, has_phone: true };
const rows = [
  {
    kind: 'staff',
    id: 's1',
    name: '김상담',
    email: 'a@u.kr',
    rank: 'staff',
    role: 'consultant',
    active: false,
    disabled_reason: 'stale',
    factors: { totp: false, passkeys: 1 },
    last_login_at: null,
    last_active_at: '2026-01-01T00:00:00Z',
    devices: 2,
    must_change: false,
  },
  {
    kind: 'team',
    id: 'm1',
    name: '박팀원',
    email: null,
    rank: 'team',
    role: 'member',
    active: true,
    disabled_reason: null,
    factors: null,
    last_login_at: null,
    last_active_at: null,
    devices: 1,
    must_change: null,
  },
];
const preview = {
  days: 30,
  includes_admins: false,
  running: false,
  accounts: [{ id: 's1', name: '김상담', role: 'consultant', last_active_at: '2026-01-01T00:00:00Z' }],
};

const routes = (on: boolean, developer = false) => ({
  ...STEP_UP,
  'GET /v1/admin/staff': [consultant],
  'GET /v1/admin/features': { features: { access_review: on }, viewer_is_developer: developer },
  'GET /v1/admin/access/review': { accounts: rows },
  'GET /v1/admin/access/review.csv': needsStepUp('kind,rank'),
  'GET /v1/admin/access/stale-preview': preview,
});

describe('접근 점검', () => {
  it('lists the accounts below the admin, downloads the CSV after the step-up and previews stale accounts', async () => {
    const { calls } = await mount(<StaffScreen />, routes(true));
    await fireEvent.press(await screen.findByRole('button', { name: t('arTab') }));
    expect(await screen.findByText('박팀원')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(new RegExp(t('arAutoOff')))).toBeTruthy();
    expect(screen.getByText(new RegExp(t('arPasskeys', { n: 1 })))).toBeTruthy();
    expect(screen.getByText(new RegExp(`^${t('arTeamMember')} · `))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('clExport') }));
    await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
    await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/access/review.csv')).toHaveLength(2));
    expect(sent(calls, 'GET /v1/admin/access/review.csv').at(-1)?.headers.get('X-Step-Up')).toBe('su1');

    await fireEvent.changeText(screen.getByLabelText(t('arStaleDays')), '30');
    await fireEvent.press(screen.getByRole('button', { name: t('arStalePreview') }));
    expect(await screen.findByText(t('arStaleWould', { n: 1 }))).toBeTruthy();
    expect(sent(calls, 'GET /v1/admin/access/stale-preview').at(-1)?.query).toBe('?days=30');
    expect(screen.getByText(t('arStaleIdle'))).toBeTruthy();
  });

  it('stays hidden from admins while the switch is off, and open to the developer', async () => {
    const { calls } = await mount(<StaffScreen />, routes(false));
    expect(await screen.findByText('김상담')).toBeTruthy();
    expectAccessiblePressables();
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/features').length).toBeGreaterThan(0));
    expect(screen.queryByRole('button', { name: t('arTab') })).toBeNull();
    expect(sent(calls, 'GET /v1/admin/access/review')).toHaveLength(0);
  });

  it('shows the developer the review while the switch is off (its self-test)', async () => {
    await mount(<StaffScreen />, routes(false, true));
    expect(await screen.findByRole('button', { name: t('arTab') })).toBeTruthy();
    expectAccessiblePressables();
  });
});

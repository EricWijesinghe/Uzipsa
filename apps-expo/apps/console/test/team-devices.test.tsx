import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { FakeCall } from '@uzipsa/api/src/testing';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor } from '../src/nav';
import TeamDevicesScreen from '../src/screens/team-devices';
import { mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);

const waiting = {
  id: 'd2',
  actor_kind: 'pro',
  actor_id: 'p1',
  name: '김팀장',
  phone: '01012345678',
  label: 'android 35',
  status: 'pending',
  approved_via: null,
  created_at: '2030-01-10T01:00:00Z',
  approved_at: null,
};
const bound = { ...waiting, id: 'd1', label: 'android 34', status: 'active', approved_via: 'first' };

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('nav', () => {
  it('lists 팀 앱 기기 for admins only, while the team app switch is on', () => {
    const slugs = (role: string, f?: Record<string, boolean>) =>
      groupsFor(role, f).flatMap((g) => g.sections.map((s) => s.slug));
    expect(slugs('staff_admin')).not.toContain('team-devices');
    expect(slugs('staff_admin', { team_app: true })).toContain('team-devices');
    expect(slugs('staff_consultant', { team_app: true })).not.toContain('team-devices');
    expect(findSection('team-devices', 'staff_admin', { team_app: false })).toBeUndefined();
  });
});

describe('팀 앱 기기', () => {
  it('approves a waiting phone and cuts off a bound one, each with the password again', async () => {
    const { calls } = await mount(<TeamDevicesScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: { team_app: true }, viewer_is_developer: false },
      'GET /v1/admin/team/devices': (c: FakeCall) => ({ body: c.query.includes('all') ? [waiting, bound] : [waiting] }),
      'POST /v1/admin/team/devices/d2/approve': needsStepUp({ ok: true }),
      'POST /v1/admin/team/devices/d1/revoke': needsStepUp({ ok: true }),
    });
    expect(await screen.findByText(/김팀장 \(팀장\) · 010-1234-5678 · Android/)).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText(t('tdReviewTitle'))).toBeNull();

    await fireEvent.press(screen.getByRole('button', { name: t('tdApprove') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/team/devices/d2/approve')).toHaveLength(2));

    await fireEvent.press(screen.getByRole('button', { name: t('tdShowAll') }));
    // Both phones listed: the bound one brings its 끊기 button.
    expect(await screen.findByRole('button', { name: t('tdRevoke') })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('tdRevoke') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/team/devices/d1/revoke').length).toBeGreaterThan(0));
    expect(sent(calls, 'POST /v1/admin/team/devices/d1/revoke').at(-1)?.headers.get('X-Step-Up')).toBe('su1');
  });

  it('shows the developer the team review login', async () => {
    const { calls } = await mount(<TeamDevicesScreen />, {
      ...STEP_UP,
      'GET /v1/admin/features': { features: { team_app: true }, viewer_is_developer: true },
      'GET /v1/admin/team/devices': [],
      'PUT /v1/admin/setup/team-review': needsStepUp({ phone: '01099990000', expires_at: 'x', jobs: 2 }),
    });
    expect(await screen.findByText(t('tdEmptyPending'))).toBeTruthy();
    expectAccessiblePressables();
    expect(await screen.findByText(t('tdReviewTitle'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cReviewPhone')), '010-9999-0000');
    await fireEvent.changeText(screen.getByLabelText(t('cReviewCode')), '135790');
    await fireEvent.press(screen.getByRole('button', { name: t('cReviewEnable') }));
    await stepUp();
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/setup/team-review')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/setup/team-review')[1]?.body).toEqual({ phone: '01099990000', code: '135790' });
  });
});

import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { CrewRequest } from '@uzipsa/api';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor } from '../src/nav';
import WorkersScreen, { needsPick, wageInput } from '../src/screens/workers';
import { fail, mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const ask = (over: Partial<CrewRequest> = {}): CrewRequest => ({
  id: 7,
  date: '2026-12-02',
  leader_id: 'L1',
  leader_name: '한빛',
  member_id: 'W1',
  member_name: '이민수',
  headcount: 1,
  note: null,
  status: 'open',
  created_at: '2026-12-01T01:00:00Z',
  ...over,
});
const POOL = { workers: [{ id: 'W1', name: '이민수', phone: '01012345678', status: 'active', base_day_wage: 130000 }] };

describe('작업자 nav and helpers', () => {
  it('lists the screen only while the team app switch is on', () => {
    const slugs = (f?: Record<string, boolean>) =>
      groupsFor('staff_consultant', f).flatMap((g) => g.sections.map((x) => x.slug));
    expect(slugs()).not.toContain('workers');
    expect(slugs({ team_app: true })).toContain('workers');
    expect(findSection('workers', 'staff_consultant')?.slug).toBe('workers');
  });

  it('reads the typed wage and knows which asks need workers picked', () => {
    expect(wageInput('')).toEqual({ ok: true, value: null });
    expect(wageInput('130,000')).toEqual({ ok: true, value: 130000 });
    expect(wageInput('-1').ok).toBe(false);
    expect(wageInput('abc').ok).toBe(false);
    expect(needsPick(ask())).toBe(false);
    expect(needsPick(ask({ member_id: null, member_name: null, headcount: 2 }))).toBe(true);
  });
});

describe('작업자 screen', () => {
  it('says the screen is off while the server answers 404', async () => {
    await mount(
      <WorkersScreen />,
      { 'GET /v1/admin/workers': fail(404, 'not_found'), 'GET /v1/admin/crew-requests': fail(404, 'not_found') },
      'staff_consultant',
    );
    expect(await screen.findByText(t('wkOff'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('approves a leader proposal as is', async () => {
    const { calls } = await mount(
      <WorkersScreen />,
      {
        'GET /v1/admin/workers': POOL,
        'GET /v1/admin/crew-requests': { requests: [ask()] },
        'POST /v1/admin/crew-requests/7/decide': { status: 'approved', offered: 1 },
      },
      'staff_consultant',
    );
    await fireEvent.press(await screen.findByRole('button', { name: t('wkApprove') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/crew-requests/7/decide')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/crew-requests/7/decide')[0]?.body).toEqual({ approve: true });
    // consultants read the pool; wage and removal are the admin's
    expect(screen.queryByRole('button', { name: t('wkSetWage') })).toBeNull();
  });
});

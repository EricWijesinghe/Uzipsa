import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { CrewTally, CrewThread, OfficeTeamStats } from '@uzipsa/api';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor } from '../src/nav';
import CrewScreen, { rangeFor, tallyLines } from '../src/screens/crew';
import { mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const ON = { features: { team_app: true } };

const tally = (over: Partial<CrewTally> = {}): CrewTally => ({
  jobs_assigned: 4,
  jobs_done: 3,
  jobs_cancelled: 0,
  revenue: 380_000,
  rating_avg: 4.5,
  rating_count: 2,
  checked_in: 3,
  on_time: 2,
  on_time_rate: 0.667,
  ...over,
});

const STATS: OfficeTeamStats = {
  from: '2026-11-25',
  to: '2026-12-01',
  totals: tally({ revenue: 500_000 }),
  leaders: [
    { id: 'L1', name: '박반장', team_name: '1팀', ...tally() },
    {
      id: 'L2',
      name: '최반장',
      team_name: null,
      ...tally({ revenue: 0, jobs_done: 0, rating_avg: null, rating_count: 0, on_time_rate: null }),
    },
  ],
};

const THREAD: CrewThread = {
  id: 'T1',
  topic: 'crew',
  last_message_at: '2026-12-01T00:00:00Z',
  last_message: { kind: 'text', body: { text: '내일 9시 도착' } },
  unread_staff: 1,
  role: 'team_leader',
  member_id: null,
  person_name: '박반장',
  team_name: '1팀',
};

// Only the date is fixed; timers stay real so the screen's queries and waitFor run as usual.
const REAL_TIMERS = [
  'setTimeout',
  'clearTimeout',
  'setInterval',
  'clearInterval',
  'setImmediate',
  'clearImmediate',
  'nextTick',
  'queueMicrotask',
  'requestAnimationFrame',
  'cancelAnimationFrame',
  'requestIdleCallback',
  'cancelIdleCallback',
  'hrtime',
  'performance',
] as const;

describe('팀 nav and helpers', () => {
  it('lists 팀 only while the team app switch is on, and keeps its link reachable', () => {
    const slugs = (f?: Record<string, boolean>) =>
      groupsFor('staff_consultant', f).flatMap((g) => g.sections.map((x) => x.slug));
    expect(slugs()).not.toContain('crew');
    expect(slugs({ team_app: true })).toContain('crew');
    expect(findSection('crew', 'staff_consultant')?.label).toBe('crwTitle');
  });

  it('turns range chips into visit dates of at most a month', () => {
    expect(rangeFor('7d', '2026-12-01')).toEqual(['2026-11-25', '2026-12-01']);
    expect(rangeFor('month', '2026-12-01')).toEqual(['2026-12-01', '2026-12-01']);
    expect(rangeFor('last_month', '2026-12-15')).toEqual(['2026-11-01', '2026-11-30']);
    expect(rangeFor('last_month', '2026-03-10')).toEqual(['2026-02-01', '2026-02-28']);
    expect(rangeFor('last_month', '2027-01-05')).toEqual(['2026-12-01', '2026-12-31']);
  });

  it('reads a tally as lines and shows a dash for what was not measured', () => {
    expect(tallyLines(t, tally())).toEqual({
      done: t('crwJobsDone', { done: 3, assigned: 4 }),
      rating: t('crwRatingValue', { avg: '4.5', count: 2 }),
      onTime: t('crwOnTimeValue', { rate: 67, onTime: 2, checkedIn: 3 }),
    });
    const none = tallyLines(t, tally({ rating_avg: null, on_time_rate: null }));
    expect(none.rating).toBe(t('crwNone'));
    expect(none.onTime).toBe(t('crwNone'));
  });
});

describe('팀 screen', () => {
  it('says the screen is off while the switch is off', async () => {
    await mount(<CrewScreen />, { 'GET /v1/admin/features': { features: {} } }, 'staff_consultant');
    expect(await screen.findByText(t('crwOff'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('shows the totals and each leader for the chosen range', async () => {
    // Mid-month: on the 7th the 7-day and month ranges are the same days and nothing is fetched again.
    jest.useFakeTimers({ now: Date.UTC(2030, 0, 15, 3), doNotFake: [...REAL_TIMERS] });
    const { calls } = await mount(
      <CrewScreen />,
      { 'GET /v1/admin/features': ON, 'GET /v1/admin/team-stats': STATS },
      'staff_consultant',
    );
    expect(await screen.findByText('1팀')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('최반장')).toBeTruthy();
    expect(screen.getByText(t('crwTotals'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('crwRangeMonth') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/team-stats').length).toBeGreaterThan(1));
    jest.useRealTimers();
  });

  it('lists crew threads with who wrote, and opens one', async () => {
    await mount(
      <CrewScreen />,
      {
        'GET /v1/admin/features': ON,
        'GET /v1/admin/team-stats': STATS,
        'GET /v1/admin/crew-threads': [THREAD],
        'GET /v1/admin/threads/T1/messages': [],
        'POST /v1/admin/threads/T1/read': { ok: true },
      },
      'staff_consultant',
    );
    await screen.findByText('1팀');
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('crwTabChat') }));
    const row = await screen.findByText(`박반장 · ${t('crwLeader')} · 1팀`);
    expect(screen.getByText('내일 9시 도착')).toBeTruthy();
    await fireEvent.press(row);
    expect(await screen.findAllByText('박반장')).toBeTruthy();
  });

  it('lets an admin post a notice for team leaders, and a consultant only read', async () => {
    const routes = {
      'GET /v1/admin/features': ON,
      'GET /v1/admin/team-stats': STATS,
      'GET /v1/admin/crew-notices': [],
      'POST /v1/admin/crew-notices': { id: 1 },
    };
    const { calls } = await mount(<CrewScreen />, routes, 'staff_admin');
    await screen.findByText('1팀');
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('crwTabNotices') }));
    await fireEvent.press(await screen.findByRole('button', { name: t('crwNoticeNew') }));
    await fireEvent.press(screen.getByRole('button', { name: t('crwAudLeaders') }));
    await fireEvent.changeText(screen.getByLabelText(t('crwNoticeTitle')), ' 내일 일정 ');
    await fireEvent.changeText(screen.getByLabelText(t('crwNoticeBody')), '7시 집합');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/crew-notices')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/crew-notices')[0]?.body).toEqual({
      audience: 'leaders',
      title: '내일 일정',
      body: '7시 집합',
      pinned: false,
      active: true,
    });
    expect(await screen.findByText(t('crwNoticeSaved'))).toBeTruthy();
  });

  it('shows a consultant the notices without the write button', async () => {
    await mount(
      <CrewScreen />,
      {
        'GET /v1/admin/features': ON,
        'GET /v1/admin/team-stats': STATS,
        'GET /v1/admin/crew-notices': [
          {
            id: 3,
            audience: 'workers',
            title: '안전 수칙',
            body: '장갑 착용',
            pinned: true,
            active: true,
            created_at: '2026-12-01T00:00:00Z',
            updated_at: '2026-12-01T00:00:00Z',
          },
        ],
      },
      'staff_consultant',
    );
    await screen.findByText('1팀');
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: t('crwTabNotices') }));
    expect(await screen.findByText('안전 수칙')).toBeTruthy();
    expect(screen.getByText(t('crwAdminWrites'))).toBeTruthy();
    expect(screen.queryByRole('button', { name: t('crwNoticeNew') })).toBeNull();
  });
});

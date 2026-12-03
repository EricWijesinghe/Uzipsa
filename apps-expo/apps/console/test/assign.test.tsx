import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import type { AssignBoard } from '@uzipsa/api';
import { hourLabel } from '@uzipsa/domain';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor } from '../src/nav';
import AssignScreen, { columns, picked, progressPill } from '../src/screens/assign';
import OpsScreen from '../src/screens/ops';
import { fail, mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const job = (id: string, over: Partial<AssignBoard['jobs'][number]> = {}): AssignBoard['jobs'][number] => ({
  id,
  number: `N-${id}`,
  service_code: 'kitchen',
  start_hour: 9,
  minutes: 120,
  status: 1,
  leader_id: null,
  team_name: null,
  version: 0,
  started: false,
  movable: true,
  area: '서울 강남구',
  customer_name: '김*은',
  ...over,
});

const BOARD: AssignBoard = {
  date: '2026-12-10',
  leaders: [
    { id: 'L1', name: '박반장', team_name: '1팀', live: true },
    { id: 'L2', name: '최반장', team_name: '2팀', live: true },
    { id: 'L3', name: '정반장', team_name: null, live: false },
  ],
  jobs: [
    job('a'),
    job('b', { version: 2 }),
    job('c', { leader_id: 'L1', status: 2, version: 1 }),
    job('d', { leader_id: 'L1', status: 2, started: true, movable: false }),
  ],
  workers: [
    { id: 'W1', name: '이민수', leader_id: 'L1', day_status: 'pending' },
    { id: 'W2', name: '한지수', leader_id: null, day_status: null },
  ],
};

const card = (id: string) =>
  screen.getByRole('checkbox', {
    name: t('asgSelect', { label: `${hourLabel(9, 'ko')} · ${t('svc_kitchen')}, N-${id}` }),
  });

describe('배정 nav', () => {
  it('lists the board only while the team app switch is on, and keeps its link reachable', () => {
    const slugs = (f?: Record<string, boolean>) =>
      groupsFor('staff_consultant', f).flatMap((g) => g.sections.map((x) => x.slug));
    expect(slugs()).not.toContain('assign');
    expect(slugs({ team_app: false })).not.toContain('assign');
    expect(slugs({ team_app: true }).slice(0, 3)).toEqual(['inbox', 'schedule', 'assign']);
    expect(findSection('assign', 'staff_consultant')?.slug).toBe('assign');
    expect(findSection('banners', 'staff_consultant')).toBeUndefined();
  });
});

describe('배정 board helpers', () => {
  it('puts unassigned jobs first and each leader with their own', () => {
    const cols = columns(BOARD);
    expect(cols.map((c) => c.leader?.id ?? null)).toEqual([null, 'L1', 'L2', 'L3']);
    expect(cols[0]?.jobs.map((j) => j.id)).toEqual(['a', 'b']);
    expect(cols[1]?.jobs.map((j) => j.id)).toEqual(['c', 'd']);
  });
  it('sends only selected jobs that can still move', () => {
    expect(picked(BOARD, new Set(['a', 'd', 'gone'])).map((j) => j.id)).toEqual(['a']);
  });
  it('shows the team app step live: arrived, then started, then done', () => {
    expect(progressPill(job('x', { status: 2 }))).toBeNull();
    expect(progressPill(job('x', { status: 2, progress: 'arrived', started: true }))?.key).toBe('asgArrived');
    expect(progressPill(job('x', { status: 2, progress: 'started', started: true }))?.key).toBe('asgStarted');
    expect(progressPill(job('x', { status: 2, started: true }))?.key).toBe('asgStarted');
    expect(progressPill(job('x', { status: 3, progress: 'done' }))).toEqual({ tone: 'done', key: 'asgDone' });
  });
});

describe('배정 board', () => {
  it('says the board is off while the server answers 404', async () => {
    await mount(<AssignScreen />, { 'GET /v1/admin/assign/board': fail(404, 'not_found') }, 'staff_consultant');
    expect(await screen.findByText(t('asgOff'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('assigns the selected jobs to a leader with the versions the board showed', async () => {
    const { calls } = await mount(
      <AssignScreen />,
      { 'GET /v1/admin/assign/board': BOARD, 'POST /v1/admin/assign': { changed: 2 } },
      'staff_consultant',
    );
    await screen.findAllByText('1팀');
    expectAccessiblePressables();
    expect(card('d').props.accessibilityState).toMatchObject({ disabled: true });
    await fireEvent.press(card('a'));
    await fireEvent.press(card('b'));
    expect(await screen.findByText(t('asgSelected', { count: 2 }))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('asgAssignTo') }));
    // A suspended leader is never offered.
    expect(screen.queryByRole('radio', { name: '정반장' })).toBeNull();
    await fireEvent.press(screen.getByRole('radio', { name: '2팀' }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/assign')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/assign')[0]?.body).toEqual({
      items: [
        { id: 'a', version: 0 },
        { id: 'b', version: 2 },
      ],
      leader_id: 'L2',
    });
    expect(await screen.findByText(t('asgSaved'))).toBeTruthy();
  });

  it('unassigns at once and explains a board that went stale', async () => {
    const { calls } = await mount(
      <AssignScreen />,
      { 'GET /v1/admin/assign/board': BOARD, 'POST /v1/admin/assign': fail(409, 'booking_changed') },
      'staff_consultant',
    );
    await screen.findAllByText('1팀');
    expectAccessiblePressables();
    await fireEvent.press(card('c'));
    await fireEvent.press(screen.getByRole('button', { name: t('asgUnassign') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/assign')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/assign')[0]?.body).toEqual({
      items: [{ id: 'c', version: 1 }],
      leader_id: null,
    });
    expect(await screen.findByText(t('asgChanged'))).toBeTruthy();
  });

  it('swaps two leaders and gives a worker no leader for the day', async () => {
    const { calls } = await mount(
      <AssignScreen />,
      {
        'GET /v1/admin/assign/board': BOARD,
        'POST /v1/admin/assign/swap': { jobs: 1, workers: 1 },
        'PUT /v1/admin/assign/crew-days': {},
      },
      'staff_consultant',
    );
    await screen.findAllByText('1팀');
    expectAccessiblePressables();
    await fireEvent.press(screen.getAllByRole('button', { name: t('asgSwap') })[0]!);
    expect(screen.queryByRole('radio', { name: '1팀' })).toBeNull();
    await fireEvent.press(screen.getByRole('radio', { name: '2팀' }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('asgSwap') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/assign/swap')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/assign/swap')[0]?.body).toEqual({
      date: expect.any(String),
      leader_a: 'L1',
      leader_b: 'L2',
    });

    await fireEvent.press(await screen.findByText('이민수', { exact: true }));
    await fireEvent.press(await screen.findByRole('radio', { name: t('asgNoLeader') }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/assign/crew-days')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/assign/crew-days')[0]?.body).toEqual({
      date: expect.any(String),
      member_id: 'W1',
      leader_id: null,
    });
  });

  it('keeps hidden bits in the layout but out of reach, so nothing pops when they show', async () => {
    await mount(<AssignScreen />, { 'GET /v1/admin/assign/board': BOARD }, 'staff_consultant');
    await screen.findAllByText('1팀');
    expectAccessiblePressables();
    // Every column holds its "no jobs" note; only the empty ones (2팀, 정반장) show it.
    expect(screen.getAllByText(t('asgNoJobs'), { includeHiddenElements: true })).toHaveLength(4);
    expect(screen.getAllByText(t('asgNoJobs'))).toHaveLength(2);
    // The suspended leader's swap and, on today, the Today button are there but hidden.
    expect(screen.getAllByRole('button', { name: t('asgSwap') })).toHaveLength(2);
    expect(screen.queryByRole('button', { name: t('cToday') })).toBeNull();
    expect(screen.getByRole('button', { name: t('cToday'), includeHiddenElements: true })).toBeTruthy();
    // The selection bar is not there until a job is picked; the worker's answer sits on the leader line.
    expect(screen.queryByText(t('asgSelected', { count: 1 }))).toBeNull();
    expect(screen.getByText(`1팀 · ${t('asgDayPending')}`)).toBeTruthy();
  });
});

describe('team app switch', () => {
  it('lets the developer turn the team app and board on', async () => {
    const { calls } = await mount(<OpsScreen />, {
      'GET /v1/admin/features': { features: { team_app: false }, viewer_is_developer: true },
      'PUT /v1/admin/features/team_app': { features: { team_app: true } },
      'GET /v1/admin/config': { flags: {}, maintenance: { on: false, message: '' } },
    });
    await fireEvent(await screen.findByLabelText(t('teamAppSwitch')), 'valueChange', true);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/features/team_app')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/features/team_app')[0]?.body).toEqual({ on: true });
  });
});

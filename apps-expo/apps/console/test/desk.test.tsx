// M5.2c: the quotes desk, subscriptions and renewal calendar ported from the previous console, on its server routes.

import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { addDays, seoulDate } from '@uzipsa/domain';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import { findSection, groupsFor } from '../src/nav';
import QuotesScreen, { quoteQuery } from '../src/screens/quotes';
import RenewalsScreen, { daysText, isDay, kindLabel, renewalDraft } from '../src/screens/renewals';
import SubscriptionsScreen, { subLines, toggleAction } from '../src/screens/subscriptions';
import { mount, sent, t } from './harness';

jest.setTimeout(30_000);
const mockPush = jest.fn();
jest.mock('expo-router', () => ({
  useLocalSearchParams: () => ({}),
  router: { push: (href: string) => mockPush(href), replace: jest.fn() },
}));
jest.mock('../src/files', () => ({ pickFile: async () => null, saveBlob: () => undefined }));

const SUB = {
  id: 's1',
  service_code: 'kitchen',
  cadence_weeks: 2,
  weekday: 1,
  start_hour: 9,
  status: 'active' as const,
};
const PAUSED = { ...SUB, id: 's2', status: 'paused' as const };
const CANCELLED = { ...SUB, id: 's3', status: 'cancelled' as const };

const RENEWALS = {
  today: '2026-12-01',
  kinds: ['domain', 'hosting'],
  items: [
    { id: 'r1', kind: 'domain', name: 'uzipsa.co.kr', due_on: '2026-12-31', days_left: 30 },
    { id: 'keys_test', kind: 'keys_test', name: '키 점검', due_on: '2027-06-01', days_left: 182 },
  ],
};

describe('desk helpers', () => {
  it('ask the server for open quotes of every date', () => {
    expect(quoteQuery('', '  ')).toEqual({ status: 0, service: null, q: null });
    expect(quoteQuery('move_in', ' 010 ')).toEqual({ status: 0, service: 'move_in', q: '010' });
  });

  it('describe a subscription and pick its toggle', () => {
    const service = (c: string) => `[${c}]`;
    expect(subLines(t, service, SUB, 'ko')[0]).toBe(`[kitchen] · ${t('subBiweekly')}`);
    expect(subLines(t, service, SUB, 'ko')[1]).toContain(`${t('subStatusActive')} · ${t('cgWeekdayTue')}`);
    expect(toggleAction(SUB)).toBe('pause');
    expect(toggleAction(PAUSED)).toBe('resume');
  });

  it('check renewal input as the server does', () => {
    expect(isDay('2027-02-28')).toBe(true);
    expect(isDay('2027-02-30')).toBe(false);
    expect(isDay('2027-2-3')).toBe(false);
    expect(renewalDraft('hosting', ' 서버 ', '2027-01-31')).toEqual({
      kind: 'hosting',
      name: '서버',
      due_on: '2027-01-31',
    });
    expect(renewalDraft('domain', ' ', '2027-01-31')).toBe('rnwNameError');
    expect(renewalDraft('domain', 'x'.repeat(81), '2027-01-31')).toBe('rnwNameError');
    // the server counts code points: 80 emoji fit, 81 do not
    expect(renewalDraft('domain', '😀'.repeat(80), '2027-01-31')).toEqual({
      kind: 'domain',
      name: '😀'.repeat(80),
      due_on: '2027-01-31',
    });
    expect(renewalDraft('domain', '😀'.repeat(81), '2027-01-31')).toBe('rnwNameError');
    expect(renewalDraft('domain', 'a', '31/01/2027')).toBe('rnwDateError');
    expect(daysText(t, -1)).toBe(t('rnwOverdue'));
    expect(daysText(t, 0)).toBe(t('rnwToday'));
    expect(daysText(t, 5)).toBe(t('rnwDaysLeft', { n: 5 }));
    expect(kindLabel(t, 'keys_test')).toBe(t('rnwKindKeysTest'));
    expect(kindLabel(t, 'something')).toBe(t('rnwKindOther'));
  });

  it('keep subscriptions and renewals to admins, like their server routes', () => {
    const consultant = groupsFor('staff_consultant').flatMap((g) => g.sections.map((sct) => sct.slug));
    expect(consultant).toContain('quotes');
    expect(consultant).not.toContain('subscriptions');
    expect(consultant).not.toContain('renewals');
    expect(findSection('subscriptions', 'staff_admin')?.slug).toBe('subscriptions');
  });
});

describe('정기 청소 구독', () => {
  it('filters by status, pauses, resumes and edits the schedule', async () => {
    const { calls } = await mount(<SubscriptionsScreen />, {
      'GET /v1/admin/subscriptions': [SUB, PAUSED, CANCELLED],
      'POST /v1/admin/subscriptions/s1/pause': PAUSED,
      'POST /v1/admin/subscriptions/s2/resume': SUB,
      'PUT /v1/admin/subscriptions/s1': SUB,
    });
    await screen.findAllByText(new RegExp(t('subBiweekly')));
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/admin/subscriptions')[0]?.query).toBe('');
    // a cancelled one has no buttons: two of each for three rows
    expect(screen.getAllByRole('button', { name: t('cgSubEdit') })).toHaveLength(2);
    expect(screen.queryByText(t('subListCapped'))).toBeNull();

    // the paused filter chip reads the same as the pause button: the row's button comes last
    await fireEvent.press(screen.getAllByRole('button', { name: t('subPause') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/subscriptions/s1/pause')).toHaveLength(1));
    await fireEvent.press(screen.getByRole('button', { name: t('subResume') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/subscriptions/s2/resume')).toHaveLength(1));

    await fireEvent.press(screen.getAllByRole('button', { name: t('cgSubEdit') })[0]!);
    await fireEvent.press(await screen.findByRole('button', { name: t('subWeekly') }));
    await fireEvent.press(screen.getByRole('button', { name: t('cgWeekdayFri') }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('save') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/subscriptions/s1')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/subscriptions/s1')[0]?.body).toEqual({
      cadence_weeks: 1,
      weekday: 4,
      start_hour: 9,
    });

    await fireEvent.press(screen.getAllByRole('button', { name: t('subStatusPaused') })[0]!);
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/subscriptions').at(-1)?.query).toBe('?status=paused'));
  });
});

describe('정기 청소 구독 상한', () => {
  it('says when the list stops at the server limit', async () => {
    const full = Array.from({ length: 200 }, (_, i) => ({ ...CANCELLED, id: `c${i}` }));
    await mount(<SubscriptionsScreen />, { 'GET /v1/admin/subscriptions': full });
    expect(await screen.findByText(t('subListCapped'))).toBeTruthy();
    expectAccessiblePressables();
  });
});

describe('갱신 일정', () => {
  it('keeps a kind only the server knows when the item is edited', async () => {
    const { calls } = await mount(<RenewalsScreen />, {
      'GET /v1/admin/renewals': {
        today: '2026-12-01',
        kinds: ['domain', 'cdn'],
        items: [{ id: 'r9', kind: 'cdn', name: 'edge', due_on: '2027-03-01', days_left: 90 }],
      },
      'PUT /v1/admin/renewals/r9': { id: 'r9' },
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('rnwEdit') }));
    await fireEvent.press((await screen.findAllByRole('button', { name: t('rnwSave') })).at(-1)!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/renewals/r9')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/renewals/r9')[0]?.body).toEqual({
      kind: 'cdn',
      name: 'edge',
      due_on: '2027-03-01',
    });
  });

  it('lists dates, keeps the keys row read-only, adds, edits and deletes', async () => {
    const { calls } = await mount(<RenewalsScreen />, {
      'GET /v1/admin/renewals': RENEWALS,
      'POST /v1/admin/renewals': { id: 'r2' },
      'PUT /v1/admin/renewals/r1': { id: 'r1' },
      'DELETE /v1/admin/renewals/r1': { deleted: true },
    });
    expect(await screen.findByText('uzipsa.co.kr')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('rnwKeysNote'))).toBeTruthy();
    expect(screen.getAllByRole('button', { name: t('rnwEdit') })).toHaveLength(1);

    // a bad date stays in the form and sends nothing
    await fireEvent.press(screen.getByRole('button', { name: t('rnwAdd') }));
    await fireEvent.changeText(await screen.findByLabelText(t('rnwName')), '호스팅');
    await fireEvent.changeText(screen.getByLabelText(t('rnwDate')), '2027-13-01');
    await fireEvent.press(screen.getByRole('button', { name: t('rnwKindHosting') }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('rnwSave') }).at(-1)!);
    expect(await screen.findByText(t('rnwDateError'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/renewals')).toHaveLength(0);
    await fireEvent.changeText(screen.getByLabelText(t('rnwDate')), '2027-01-31');
    await fireEvent.press(screen.getAllByRole('button', { name: t('rnwSave') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/renewals')).toHaveLength(1));
    const created = sent(calls, 'POST /v1/admin/renewals')[0];
    expect(created?.body).toEqual({ kind: 'hosting', name: '호스팅', due_on: '2027-01-31' });
    expect(created?.headers.get('Idempotency-Key')).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('rnwEdit') }));
    await fireEvent.changeText(await screen.findByDisplayValue('2026-12-31'), '2027-12-31');
    await fireEvent.press(screen.getAllByRole('button', { name: t('rnwSave') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/renewals/r1')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/renewals/r1')[0]?.body).toEqual({
      kind: 'domain',
      name: 'uzipsa.co.kr',
      due_on: '2027-12-31',
    });

    await fireEvent.press(screen.getAllByRole('button', { name: t('rnwDelete') })[0]!);
    await fireEvent.press(screen.getAllByRole('button', { name: t('rnwDelete') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'DELETE /v1/admin/renewals/r1')).toHaveLength(1));
  });
});

describe('견적 데스크', () => {
  const soon = addDays(seoulDate(), 3);
  const quote = {
    id: 'b1',
    number: 'U-100',
    service_code: 'move_in',
    status: 0,
    visit_date: soon,
    start_hour: 10,
    estimate: 300000,
    final_price: null,
    address: { road_address: '서울특별시 강남구 테헤란로 1', detail: '101호' },
    answers: {},
    thread_id: 't1',
    created_at: new Date().toISOString(),
  };

  it('lists answer-priced requests with their answers, filters by stage and opens the chat', async () => {
    const answers = {
      cleaning_type: 'normal_move_in',
      layout: 'three_rooms',
      duplex: false,
      bathrooms: 2,
      elevator: true,
    };
    const requested = { ...quote, id: 'b2', number: 'U-200', final_price: 420000, thread_id: 't2' };
    const { calls } = await mount(
      <QuotesScreen />,
      {
        'GET /v1/admin/bookings': [
          { ...quote, answers },
          requested,
          { ...quote, id: 'b3', number: 'U-300', service_code: 'kitchen' },
        ],
      },
      'staff_consultant',
    );
    expect(await screen.findByText(/^U-100/)).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/admin/bookings')[0]?.query).toBe('?status=0');
    expect(screen.getByText(t('v9QuoteWaiting', { n: 1 }))).toBeTruthy();
    expect(screen.queryByText(/^U-300/)).toBeNull();
    expect(screen.queryByText(/^U-200/)).toBeNull();
    expect(
      screen.getByText(
        [
          t('type_normal_move_in'),
          t('dfLayoutThree'),
          t('v9DuplexNo'),
          t('v9Bathrooms', { n: 2 }),
          t('v9ElevatorYes'),
        ].join(' · '),
      ),
    ).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('v9QuoteRequested') }));
    expect(await screen.findByText(/^U-200/)).toBeTruthy();
    expect(screen.queryByText(/^U-100/)).toBeNull();
    await fireEvent.press(screen.getByText(/^U-200/));
    expect(mockPush).toHaveBeenCalledWith('/inbox?thread=t2');
  });
});

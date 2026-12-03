import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { i18next } from '@uzipsa/i18n';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import IntakeScreen from '../src/screens/intake';
import { IntakeCard, intakeRows } from '../src/screens/intake-card';
import { mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('expo-router', () => ({ useLocalSearchParams: () => ({}), router: { push: jest.fn(), replace: jest.fn() } }));

const tt = (key: Parameters<typeof t>[0], params?: Record<string, unknown>) =>
  i18next.t(key, (params ?? {}) as Record<string, string>);

const SUBMITTED = {
  enabled: true,
  link_active: true,
  expires_at: '2026-12-08T03:00:00Z',
  can_issue: true,
  submitted_at: '2026-12-02T05:05:00Z',
  area_pyeong: 33.5,
  house_state: 'occupied',
  time_slot: 'afternoon',
  depositor_name: '김지은',
  answers: { preferred_date: '2026-12-04', juso_district_code: '11650', pipa_version: '2026-12-01' },
  contract_snapshot: {
    pipa_agreed_at: '2026-12-02T05:05:00Z',
    contract: { id: 1, title: '표준 청소 계약서' },
    contract_agreed_at: '2026-12-02T05:05:00Z',
  },
  entry_code_set: true,
} as const;

describe('기재사항 rows', () => {
  it('lists what the customer sent and skips what was left out', () => {
    const rows = intakeRows(tt, 'ko', SUBMITTED);
    const labels = rows.map(([l]) => l);
    expect(labels).toEqual([
      t('itkArea'),
      t('itkHouse'),
      t('itkSlot'),
      t('itkPreferred'),
      t('itkDepositor'),
      t('itkEntry'),
      t('itkPipa'),
      t('itkContract'),
    ]);
    expect(rows[1]?.[1]).toBe(t('itkHouse_occupied'));
    expect(rows[5]?.[1]).toBe(t('itkEntrySet'));
    expect(rows.some(([, v]) => v.includes('1234'))).toBe(false);
    expect(intakeRows(tt, 'ko', { enabled: true })).toEqual([]);
  });
});

describe('기재사항 card', () => {
  it('stays hidden while the switch is off', async () => {
    await mount(<IntakeCard bookingId="b1" />, { 'GET /v1/admin/bookings/b1/intake': { enabled: false } });
    await waitFor(() => expect(screen.queryByText(t('itkTitle'))).toBeNull());
  });

  it('makes a link and shows its address once', async () => {
    const { calls } = await mount(<IntakeCard bookingId="b1" />, {
      'GET /v1/admin/bookings/b1/intake': { enabled: true, link_active: false, can_issue: true },
      'POST /v1/admin/bookings/b1/intake-link': {
        url: 'https://uzipsa.example/intake#tok',
        expires_at: '2026-12-08T03:00:00Z',
      },
    });
    expect(await screen.findByText(t('itkNotYet'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(await screen.findByRole('button', { name: t('itkIssue') }));
    expect(await screen.findByDisplayValue('https://uzipsa.example/intake#tok')).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/bookings/b1/intake-link')).toHaveLength(1);
  });

  it('shows the submission and the district warning, with no new link after team assignment', async () => {
    await mount(<IntakeCard bookingId="b1" />, {
      'GET /v1/admin/bookings/b1/intake': { ...SUBMITTED, can_issue: false },
    });
    expect(await screen.findByText('김지은')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('itkClosed'))).toBeTruthy();
    expect(screen.getByText(t('itkDistrictDiff', { code: '11650' }))).toBeTruthy();
    expect(screen.queryByRole('button', { name: t('itkIssue') })).toBeNull();
    expect(screen.queryByText(t('itkAddressUnverified'))).toBeNull();
  });

  it('flags an address the customer typed instead of picking', async () => {
    await mount(<IntakeCard bookingId="b1" />, {
      'GET /v1/admin/bookings/b1/intake': { ...SUBMITTED, answers: { address_unverified: true } },
    });
    expect(await screen.findByText(t('itkAddressUnverified'))).toBeTruthy();
    expectAccessiblePressables();
  });
});

describe('기재사항 list', () => {
  it('shows the off notice while the switch is off', async () => {
    await mount(<IntakeScreen />, { 'GET /v1/admin/intake': { enabled: false, items: [] } });
    expect(await screen.findByText(t('itkOff'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('lists submitted bookings and asks for the waiting ones on the other tab', async () => {
    const { calls } = await mount(<IntakeScreen />, {
      'GET /v1/admin/intake': {
        enabled: true,
        items: [
          {
            id: 'b1',
            number: 'IN100',
            service_code: 'move_in',
            visit_date: '2026-12-04',
            start_hour: 10,
            status: 1,
            submitted_at: '2026-12-02T05:05:00Z',
          },
        ],
      },
    });
    expect(await screen.findByText(/IN100/)).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByText(t('itkPendingTab')));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/intake').map((c) => c.query)).toContain('?state=pending'));
    expect(sent(calls, 'GET /v1/admin/intake')[0]?.query).toBe('?state=submitted');
  });
});

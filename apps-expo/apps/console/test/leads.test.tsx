import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import LeadsScreen, { leadLine } from '../src/screens/leads';
import PriceMatrixScreen, { parseTiers } from '../src/screens/price-matrix';
import { mount, sent, t } from './harness';

jest.setTimeout(30_000);
jest.mock('../src/files', () => ({ pickFile: async () => null, saveBlob: () => undefined }));

const ON = { features: { leads: true }, viewer_is_developer: false };
const LEAD = {
  id: 'l1',
  kind: 'blind',
  phone: '01022223333',
  name: '김고객',
  payload: { area_pyeong: 24, preferred_date: '2026-12-24', message: '거실 블라인드' },
  options: [],
  estimate: 242520,
  status: 'new',
  assigned_to: null,
  assigned_name: null,
  note: null,
};
const won = (n: number) => `${n.toLocaleString('ko-KR')}원`;

describe('lead helpers', () => {
  it('reads size bands as the server takes them', () => {
    expect(parseTiers('10:2, 30:1.1, *:1')).toEqual([
      { max_pyeong: 10, multiplier: 2 },
      { max_pyeong: 30, multiplier: 1.1 },
      { max_pyeong: null, multiplier: 1 },
    ]);
    expect(parseTiers('')).toEqual([]);
    expect(parseTiers('10:2, 10:1')).toBeNull();
    expect(parseTiers('0:2')).toBeNull();
    expect(parseTiers('ten:2')).toBeNull();
    // six decimals, so a band imported as its own price (14,000 of 15,000) comes back to the won
    expect(parseTiers('20:0.933333')).toEqual([{ max_pyeong: 20, multiplier: 0.933333 }]);
    expect(parseTiers('10:1.2345678')).toBeNull();
  });

  it('puts kind, size, date and estimate under the name', () => {
    expect(leadLine(t, won, LEAD)).toBe(
      [t('ldKindBlind'), t('ldPyeong', { n: 24 }), '2026-12-24', t('ldEstimate', { amount: '242,520원' })].join(' · '),
    );
    expect(leadLine(t, won, { kind: 'callback', payload: {} })).toBe(t('ldKindCallback'));
  });
});

describe('lead screens', () => {
  it('say the feature is off instead of loading', async () => {
    const { calls } = await mount(
      <LeadsScreen />,
      { 'GET /v1/admin/features': { features: { leads: false } } },
      'staff_consultant',
    );
    expect(await screen.findByText(t('ldOff'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/admin/leads')).toHaveLength(0);
  });

  it('let a consultant take a lead and move it on', async () => {
    const { calls } = await mount(
      <LeadsScreen />,
      { 'GET /v1/admin/features': ON, 'GET /v1/admin/leads': { items: [LEAD] }, 'PUT /v1/admin/leads/l1': LEAD },
      'staff_consultant',
    );
    expect(await screen.findByText('거실 블라인드')).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/admin/leads')[0]?.query).toBe('?status=new');
    await fireEvent.press(screen.getByRole('button', { name: t('ldTake') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/leads/l1')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/leads/l1')[0]?.body).toEqual({ assigned_to: 'me' });
    await fireEvent.press(screen.getAllByRole('button', { name: t('ldStatusContacted') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/leads/l1')).toHaveLength(2));
    expect(sent(calls, 'PUT /v1/admin/leads/l1')[1]?.body).toEqual({ status: 'contacted' });
  });

  it('quote from the price table and keep editing to admins', async () => {
    const matrix = {
      items: [
        {
          id: 1,
          region_code: 'gj',
          service: 'move_in',
          price_per_pyeong: 11000,
          active: true,
          tiers: [{ max_pyeong: null, multiplier: '1.000' }],
        },
      ],
      adjustments: [{ kind: 'condition', code: 'occupied', multiplier: '1.150' }],
      addons: [],
      brands: [],
      sources: [],
      regions: [{ code: 'gj', name: '광주' }],
    };
    const quote = {
      total: 176000,
      low: 167200,
      high: 190080,
      tier_price_per_pyeong: 22000,
      pyeong: 8,
      area_amount: 176000,
    };
    const { calls } = await mount(
      <PriceMatrixScreen />,
      {
        'GET /v1/admin/features': ON,
        'GET /v1/admin/price-matrix': matrix,
        'GET /v1/admin/price-matrix/quote': { quote },
      },
      'staff_consultant',
    );
    expect(await screen.findByText(t('pmReadOnly'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText(t('pmAdd'))).toBeNull();
    await fireEvent.changeText(screen.getByLabelText(t('pmPyeong')), '8');
    await fireEvent.press(screen.getByRole('button', { name: t('pmCalc') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/price-matrix/quote')).toHaveLength(1));
    expect(sent(calls, 'GET /v1/admin/price-matrix/quote')[0]?.query).toBe('?pyeong=8&condition=new&housing=apartment');
    expect(
      await screen.findByText(t('pmTotal', { total: '176,000원', low: '167,200원', high: '190,080원' })),
    ).toBeTruthy();
  });
});

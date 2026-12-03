import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import FinanceScreen, { bpsPercent, n, payout, periodQuery, share } from '../src/screens/finance';
import { approvalOk, invoiceLine, issuedOnOk, vatYear } from '../src/screens/finance-tax';
import { fail, mount, needsStepUp, sent, STEP_UP, t } from './harness';

jest.setTimeout(30_000);
const mockSaved: string[] = [];
jest.mock('../src/files', () => ({
  pickFile: async () => null,
  saveBlob: (_b: unknown, name: string) => mockSaved.push(name),
}));

const SUMMARY = {
  gross: 1_000_000,
  net_revenue: 900_000,
  platform_fee: 150_000,
  vat_estimate: 15_000,
  avg_order_value: 100_000,
  cancellation_bps: 1234,
  payouts: { paid: 500_000, pending: 200_000 },
  payment_methods: [
    { method: 'card', count: 3, amount: 750_000 },
    { method: 'transfer', count: 1, amount: 250_000 },
  ],
  recurring: { mrr: 30_000, churn_bps: 500, active: 2, recognized: 60_000 },
};
const INVOICE = {
  id: 'ti1',
  company_name: '말끔상사',
  business_number: '1234567890',
  state: 'requested',
  approval_number: null,
};
const REPORT = {
  'GET /v1/admin/finance/summary': SUMMARY,
  'GET /v1/admin/finance/series': [
    { key: '2026-11-01', gross: 10, net_revenue: 9, platform_fee: 1, payouts: { paid: 5 } },
  ],
  'GET /v1/admin/finance/partners': [
    {
      pro_id: 'p1',
      name: '김파트너',
      team_name: '1팀',
      jobs: 4,
      settled_gross: 400_000,
      fee: 60_000,
      net: 340_000,
      paid: 0,
      pending: 340_000,
    },
  ],
  'GET /v1/admin/finance/services': [{ service_code: 'move_in', gross: 400_000 }],
};

async function stepUp() {
  await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
  await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
}

describe('finance helpers', () => {
  it('sends a custom range only when it is two dates in order, and nothing otherwise', () => {
    expect(periodQuery('week', '', '')).toEqual({ period: 'week' });
    expect(periodQuery('custom', '2026-11-01', '2026-11-30')).toEqual({
      period: 'custom',
      from: '2026-11-01',
      to: '2026-11-30',
    });
    expect(periodQuery('custom', '2026-11-30', '2026-11-01')).toBeNull();
    expect(periodQuery('custom', '2026-02-30', '2026-03-01')).toBeNull();
    expect(periodQuery('custom', '2026-11-0', '')).toBeNull();
  });

  it('reads money and rates without trusting the shape', () => {
    expect(n({ a: 5 }, 'a')).toBe(5);
    expect(n({ a: '5' }, 'a')).toBe(0);
    expect(n(undefined, 'a')).toBe(0);
    expect(payout({ payouts: { paid: 7 } }, 'paid')).toBe(7);
    expect(payout({}, 'paid')).toBe(0);
    expect(bpsPercent(1234)).toBe('12.3%');
    expect(share(250, 1000)).toBe(' (25%)');
    expect(share(1, 0)).toBe('');
  });

  it('checks the VAT year, approval number and issue day as the server does', () => {
    expect(vatYear(' 2026 ')).toBe(2026);
    expect(vatYear('1999')).toBeNull();
    expect(vatYear('20a6')).toBeNull();
    expect(approvalOk('20261130-41000000-ab12')).toBe(true);
    expect(approvalOk('')).toBe(false);
    expect(approvalOk('승인')).toBe(false);
    expect(approvalOk('a'.repeat(41))).toBe(false);
    expect(issuedOnOk('2026-11-30', '2026-12-01')).toBe(true);
    expect(issuedOnOk('2026-12-02', '2026-12-01')).toBe(false);
    expect(issuedOnOk('2026-13-01', '2026-12-01')).toBe(false);
  });

  it('says a queued request waits until it has an approval number', () => {
    expect(invoiceLine(t, INVOICE)).toBe(t('tCashPending'));
    expect(invoiceLine(t, { approval_number: 'A1', issued_on: '2026-11-30' })).toBe(
      `${t('tApprovalNumber')}: A1 · 2026-11-30`,
    );
  });
});

describe('재무 screen', () => {
  it('shows the period report and downloads a CSV after the password', async () => {
    mockSaved.length = 0;
    const { calls } = await mount(<FinanceScreen />, {
      ...STEP_UP,
      ...REPORT,
      'GET /v1/admin/finance/export/ledger': needsStepUp('csv'),
    });
    expect(await screen.findByText('12.3%')).toBeTruthy();
    expectAccessiblePressables();
    // Design x03: the twelve figures, the methods grouped as drawn (card; the transfer under 기타 결제).
    expect(screen.getByLabelText(`${t('fCard')} 750,000원`)).toBeTruthy();
    expect(screen.getByLabelText(`${t('fOtherPay')} 250,000원`)).toBeTruthy();
    expect(screen.getByLabelText(`${t('fPayCount')} 4건`)).toBeTruthy();
    expect(sent(calls, 'GET /v1/admin/finance/summary')[0]?.query).toBe('?period=month');
    // No partners in Version 1: the payout trend and the partner table wait for the team app.
    expect(screen.queryByText('김파트너 · 1팀')).toBeNull();
    expect(sent(calls, 'GET /v1/admin/finance/series')).toHaveLength(0);

    await fireEvent.press(screen.getAllByRole('button', { name: t('fPeriodWeek') })[0]!);
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/finance/summary').at(-1)?.query).toBe('?period=week'));

    await fireEvent.press(screen.getByRole('button', { name: t('fExportLedger') }));
    await stepUp();
    await waitFor(() => expect(mockSaved).toEqual(['ledger.csv']));
    const ledger = sent(calls, 'GET /v1/admin/finance/export/ledger');
    expect(ledger.at(-1)?.query).toBe('?period=week');
    expect(ledger.at(-1)?.headers.get('X-Step-Up')).toBe('su1');
  });

  it('shows the trend and the partner table while the team app is on', async () => {
    const { calls } = await mount(<FinanceScreen />, {
      ...REPORT,
      'GET /v1/admin/features': { features: { team_app: true } },
    });
    expect(await screen.findByText('김파트너 · 1팀')).toBeTruthy();
    expect(sent(calls, 'GET /v1/admin/finance/series')[0]?.query).toBe('?grain=day&days=30');
  });

  it('exports the quarter VAT, re-exports only after confirming and marks an invoice issued', async () => {
    mockSaved.length = 0;
    const { calls } = await mount(<FinanceScreen />, {
      ...STEP_UP,
      ...REPORT,
      'GET /v1/admin/finance/tax-invoices': [INVOICE],
      'GET /v1/admin/finance/export/vat': needsStepUp('csv'),
      'POST /v1/admin/finance/export/tax-invoices/re-export': needsStepUp('csv'),
      'POST /v1/admin/finance/tax-invoices/ti1/issued': { ...INVOICE, state: 'issued' },
    });
    await fireEvent.press(await screen.findByRole('tab', { name: t('tTaxSection') }));
    expect(await screen.findByText('말끔상사 · 1234567890')).toBeTruthy();
    expectAccessiblePressables();

    await fireEvent.changeText(screen.getByLabelText(t('tVatYear')), '2025');
    await fireEvent.press(screen.getByRole('button', { name: t('tVatQuarter', { q: 2 }) }));
    await stepUp();
    await waitFor(() => expect(mockSaved).toEqual(['vat-2025-Q2.csv']));
    expect(sent(calls, 'GET /v1/admin/finance/export/vat').at(-1)?.query).toBe('?year=2025&quarter=2');

    await fireEvent.press(screen.getAllByRole('button', { name: t('tReExport') })[0]!);
    expect(sent(calls, 'POST /v1/admin/finance/export/tax-invoices/re-export')).toHaveLength(0);
    await fireEvent.press((await screen.findAllByRole('button', { name: t('tReExport') })).at(-1)!);
    await waitFor(() => expect(mockSaved).toContain('tax-invoices-again.csv'));
    expect(sent(calls, 'POST /v1/admin/finance/export/tax-invoices/re-export').at(-1)?.query).toBe(
      '?period=month&confirm=true',
    );

    await fireEvent.press(screen.getAllByRole('button', { name: t('tMarkIssued') })[0]!);
    await fireEvent.changeText(await screen.findByLabelText(t('tApprovalNumber')), ' 20261130-ab ');
    await fireEvent.changeText(screen.getByLabelText(t('tIssuedOn')), '2026-11-30');
    await fireEvent.press(screen.getAllByRole('button', { name: t('tMarkIssued') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/finance/tax-invoices/ti1/issued')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/finance/tax-invoices/ti1/issued')[0]?.body).toEqual({
      approval_number: '20261130-ab',
      issued_on: '2026-11-30',
    });
  });
  it('loads and exports nothing for a custom range until both dates are real and in order', async () => {
    mockSaved.length = 0;
    const { calls } = await mount(<FinanceScreen />, {
      ...STEP_UP,
      ...REPORT,
      'GET /v1/admin/finance/export/ledger': needsStepUp('csv'),
    });
    expect(await screen.findByText('12.3%')).toBeTruthy();
    expectAccessiblePressables();
    const ledger = () => screen.getByRole('button', { name: t('fExportLedger') });

    await fireEvent.press(screen.getByRole('button', { name: t('fPeriodCustom') }));
    expect(await screen.findByText(t('fRangeHint'))).toBeTruthy();
    expect(ledger().props.accessibilityState?.disabled).toBe(true);
    await fireEvent.changeText(screen.getByLabelText(t('fFrom')), '2026-11-30');
    await fireEvent.changeText(screen.getByLabelText(t('fTo')), '2026-11-01');
    expect(ledger().props.accessibilityState?.disabled).toBe(true);
    expect(sent(calls, 'GET /v1/admin/finance/summary').map((c) => c.query)).toEqual(['?period=month']);

    await fireEvent.changeText(screen.getByLabelText(t('fTo')), '2026-12-01');
    const range = '?period=custom&from=2026-11-30&to=2026-12-01';
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/finance/summary').at(-1)?.query).toBe(range));
    await waitFor(() => expect(ledger().props.accessibilityState?.disabled).toBeFalsy());
    await fireEvent.press(ledger());
    await stepUp();
    await waitFor(() => expect(mockSaved).toEqual(['ledger.csv']));
    expect(sent(calls, 'GET /v1/admin/finance/export/ledger').at(-1)?.query).toBe(range);
  });

  it('sends the period with the password on the withholding and tax-invoice exports', async () => {
    mockSaved.length = 0;
    const { calls } = await mount(<FinanceScreen />, {
      ...STEP_UP,
      ...REPORT,
      'GET /v1/admin/finance/tax-invoices': [],
      'GET /v1/admin/finance/export/withholding': needsStepUp('csv'),
      'GET /v1/admin/finance/export/tax-invoices': needsStepUp('csv'),
    });
    await fireEvent.press(await screen.findByRole('tab', { name: t('tTaxSection') }));
    await fireEvent.press((await screen.findAllByRole('button', { name: t('fPeriodWeek') }))[0]!);
    await fireEvent.press(await screen.findByRole('button', { name: t('tExportWithholding') }));
    await stepUp();
    await waitFor(() => expect(mockSaved).toEqual(['withholding.csv']));
    await fireEvent.press(screen.getByRole('button', { name: t('tExportTaxInvoices') }));
    await waitFor(() => expect(mockSaved).toEqual(['withholding.csv', 'tax-invoices.csv']));
    for (const route of ['GET /v1/admin/finance/export/withholding', 'GET /v1/admin/finance/export/tax-invoices']) {
      expect(sent(calls, route).at(-1)?.query).toBe('?period=week');
      expect(sent(calls, route).at(-1)?.headers.get('X-Step-Up')).toBe('su1');
    }
  });

  it('closes the issue dialog and reloads the queue when the request is no longer queued', async () => {
    let issued = false;
    const { calls } = await mount(<FinanceScreen />, {
      ...REPORT,
      'GET /v1/admin/finance/tax-invoices': () => ({
        body: [issued ? { ...INVOICE, state: 'issued', approval_number: 'B2', issued_on: '2026-11-29' } : INVOICE],
      }),
      'POST /v1/admin/finance/tax-invoices/ti1/issued': () => {
        issued = true;
        return fail(409, 'not_requested')();
      },
    });
    await fireEvent.press(await screen.findByRole('tab', { name: t('tTaxSection') }));
    await fireEvent.press((await screen.findAllByRole('button', { name: t('tMarkIssued') }))[0]!);
    expect(await screen.findByText(t('tApprovalHint'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(await screen.findByLabelText(t('tApprovalNumber')), 'A1');
    await fireEvent.changeText(screen.getByLabelText(t('tIssuedOn')), '2026-11-30');
    await fireEvent.press(screen.getAllByRole('button', { name: t('tMarkIssued') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/finance/tax-invoices/ti1/issued')).toHaveLength(1));
    expect(await screen.findByText(`${t('tApprovalNumber')}: B2 · 2026-11-29`)).toBeTruthy();
    await waitFor(() => expect(screen.queryByLabelText(t('tApprovalNumber'))).toBeNull());
  });

  it('still shows the payee approval list on its tab', async () => {
    await mount(<FinanceScreen />, { ...REPORT, 'GET /v1/admin/payout-accounts': { items: [] } });
    await fireEvent.press(await screen.findByRole('tab', { name: t('cPayeeTitle') }));
    expect(await screen.findByText(t('cPayeeEmpty'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(t('cPayeeHint'))).toBeTruthy();
  });
});

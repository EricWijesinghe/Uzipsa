import { describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';

import { ApiProvider, memoryKeyStore, type FieldState, type SettleRow } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { i18next, initI18n, type MessageKey } from '@uzipsa/i18n';
import { seoulDate } from '@uzipsa/domain';
import { ToastProvider } from '@uzipsa/ui';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import TabsLayout from '../app/(tabs)/_layout';
import Jobs from '../app/(tabs)/jobs';
import Me from '../app/(tabs)/me';
import Settle from '../app/(tabs)/settle';
import FieldScreen from '../app/job/field/[id]';
import JobDetail from '../app/job/[id]';
import SignScreen from '../app/job/sign/[id]';
import { GlassPrefProvider, setAppStore } from '../src/store';

jest.mock('expo-image-picker', () => ({
  requestCameraPermissionsAsync: async () => ({ granted: true }),
  requestMediaLibraryPermissionsAsync: async () => ({ granted: true }),
  launchCameraAsync: async () => ({ canceled: false, assets: [{ uri: 'file:///p.jpg', mimeType: 'image/jpeg' }] }),
  launchImageLibraryAsync: async () => ({ canceled: true, assets: [] }),
}));

initI18n('ko');
const tr = (key: MessageKey, params?: Record<string, string | number>) => i18next.t(key, params ?? {});
jest.setTimeout(30_000);

type Answer = { status?: number; body?: unknown } | undefined;

const FIELD: FieldState = {
  photos: { before: [], after: [] },
  photo_counts: { before: 0, after: 0 },
  inspection: null,
  inspection_notice: '검수를 마쳐 계약 종료에 동의합니다.',
  extra_amount: 0,
  extra_note: null,
  balance_requested_at: null,
  balance_collect: null,
  visit_guide_sent_at: null,
  settlement: null,
};

const ROW: SettleRow = {
  settle_kind: 'toss',
  state: 'pending',
  gross: 300000,
  fee: 60000,
  net: 240000,
  tip: 0,
  collected: 0,
  office_due: 0,
  expense_amount: 0,
  expense_note: null,
  settled_at: null,
  approved_at: null,
  in_payout: false,
  booking_id: 'j1',
  number: 'BK-1',
  district_code: '11680',
  start_hour: 9,
  price: 300000,
  extra_amount: 0,
  extra_note: null,
  deposit: 50000,
  discount: 0,
  paid_amount: 50000,
  owed: 250000,
  balance_collect: null,
};

async function setup(server: (c: FakeCall) => Answer, initialUrl: string) {
  setAppStore(memoryKeyStore());
  const { api, calls } = fakeApi((c) => {
    if (`${c.method} ${c.path}` === 'GET /v1/me/capabilities')
      return { body: { actor: 'team_leader', capabilities: {} } };
    return server(c);
  }, 'team');
  await api.session.save({ access_token: 'a1', refresh_token: 'r1', role: 'pro', subject: 's1' });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const Layout = () => (
    <ApiProvider api={api}>
      <QueryClientProvider client={queryClient}>
        <GlassPrefProvider>
          <ToastProvider>
            <Stack screenOptions={{ headerShown: false }} />
          </ToastProvider>
        </GlassPrefProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
  await renderRouter(
    {
      _layout: Layout,
      '(tabs)/_layout': TabsLayout,
      '(tabs)/jobs': Jobs,
      '(tabs)/me': Me,
      settle: Settle,
      'job/[id]': JobDetail,
      'job/field/[id]': FieldScreen,
      'job/sign/[id]': SignScreen,
    },
    { initialUrl },
  );
  return calls;
}

const at = (calls: FakeCall[], route: string) => calls.filter((c) => `${c.method} ${c.path}` === route);

describe('현장 진행', () => {
  it('sends the visit guide from the office number after showing it', async () => {
    const calls = await setup((c) => {
      const r = `${c.method} ${c.path}`;
      if (r === 'GET /v1/team/jobs/j1/field') return { body: FIELD };
      if (r === 'GET /v1/team/jobs/j1/visit-guide')
        return { body: { body: '박팀장 팀장입니다.', phone: null, throttled_until: null } };
      if (r === 'POST /v1/team/jobs/j1/visit-guide')
        return { body: { ...FIELD, visit_guide_sent_at: '2030-01-10T00:00:00Z' } };
      return undefined;
    }, '/job/field/j1');
    await fireEvent.press(await screen.findByRole('button', { name: tr('tmVisitGuideOpen') }));
    expect(await screen.findByText('박팀장 팀장입니다.')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByRole('button', { name: tr('tmSendOwnPhone') })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: tr('tmSendOffice') }));
    await waitFor(() => expect(at(calls, 'POST /v1/team/jobs/j1/visit-guide')[0]?.body).toEqual({ via: 'server' }));
    expect(await screen.findByText(tr('tmSentAt', { at: '01.10 09:00' }))).toBeTruthy();
  });

  it('saves an extra with its reason and adds a camera photo to the before side', async () => {
    const calls = await setup((c) => {
      const r = `${c.method} ${c.path}`;
      if (r === 'GET /v1/team/jobs/j1/field') return { body: FIELD };
      if (r === 'PUT /v1/team/jobs/j1/extra') return { body: { ...FIELD, extra_amount: 30000, extra_note: '베란다' } };
      if (r === 'POST /v1/uploads') return { body: { url: '/v1/files/a.jpg?sig=1' } };
      if (r === 'POST /v1/team/jobs/j1/photos')
        return {
          body: {
            ...FIELD,
            photos: { before: ['/v1/files/a.jpg?sig=1'], after: [] },
            photo_counts: { before: 1, after: 0 },
          },
        };
      return undefined;
    }, '/job/field/j1');
    await fireEvent.changeText(await screen.findByLabelText(tr('fldExtraAmount')), '30,000');
    expect(screen.getByRole('button', { name: tr('tmExtraSave') }).props.accessibilityState?.disabled).toBe(true);
    await fireEvent.changeText(screen.getByLabelText(tr('fldExtraNote')), '베란다');
    await fireEvent.press(screen.getByRole('button', { name: tr('tmExtraSave') }));
    await waitFor(() =>
      expect(at(calls, 'PUT /v1/team/jobs/j1/extra')[0]?.body).toEqual({ amount: 30000, note: '베란다' }),
    );
    await waitFor(() =>
      expect(
        screen.getAllByRole('button', { name: tr('tmPhotoCamera') })[0]?.props.accessibilityState?.disabled,
      ).toBeFalsy(),
    );
    await fireEvent.press(screen.getAllByRole('button', { name: tr('tmPhotoCamera') })[0]!);
    await waitFor(() =>
      expect(at(calls, 'POST /v1/team/jobs/j1/photos')[0]?.body).toEqual({
        side: 'before',
        photos: ['/v1/files/a.jpg?sig=1'],
      }),
    );
    expect(await screen.findByText(tr('tmPhotoCount', { n: 1 }))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('asks for the balance into the leader account only', async () => {
    const calls = await setup((c) => {
      const r = `${c.method} ${c.path}`;
      if (r === 'GET /v1/team/jobs/j1/field') return { body: FIELD };
      if (r === 'GET /v1/team/jobs/j1/balance-request')
        return { body: { body: '잔금 250,000원', account: null, throttled_until: null } };
      if (r === 'POST /v1/team/jobs/j1/balance-request')
        return { body: { ...FIELD, balance_requested_at: '2030-01-10T00:00:00Z', balance_collect: 'leader' } };
      return undefined;
    }, '/job/field/j1');
    await fireEvent.press(await screen.findByRole('button', { name: tr('tmBalanceOpen') }));
    expect(screen.queryByText(tr('fldCollectOffice'))).toBeNull();
    expect(await screen.findByText('잔금 250,000원')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: tr('tmSendOffice') }));
    await waitFor(() =>
      expect(at(calls, 'POST /v1/team/jobs/j1/balance-request')[0]?.body).toEqual({ collect: 'leader' }),
    );
  });

  it('opens from the job when it is assigned', async () => {
    await setup((c) => {
      const r = `${c.method} ${c.path}`;
      if (r === 'GET /v1/team/jobs/j1')
        return {
          body: {
            id: 'j1',
            number: 'BK-1',
            service_code: 'kitchen',
            visit_date: '2030-01-10',
            start_hour: 9,
            minutes: 120,
            status: 2,
            balance_paid: false,
            entry_code_set: false,
            customer_open: false,
            customer_name: '김*은',
            customer_phone: null,
            address: null,
            visit_notes: null,
          },
        };
      if (r === 'GET /v1/team/jobs/j1/field') return { body: FIELD };
      return undefined;
    }, '/job/j1');
    await fireEvent.press(await screen.findByRole('button', { name: tr('tmFieldOpen') }));
    expect(await screen.findByRole('button', { name: tr('tmVisitGuideOpen') })).toBeTruthy();
    expectAccessiblePressables();
  });
});

describe('정산', () => {
  it('settles the day with who collected and an expense', async () => {
    const day = seoulDate();
    const calls = await setup((c) => {
      const r = `${c.method} ${c.path}`;
      if (r === 'GET /v1/team/settle')
        return {
          body: {
            date: day,
            items: [ROW],
            totals: { collected: 0, office_due: 0, expense: 0, payout: 0 },
            approved: false,
          },
        };
      if (r === 'POST /v1/team/settle')
        return {
          body: {
            date: day,
            items: [
              {
                ...ROW,
                settled_at: 'T',
                settle_kind: 'leader_collected',
                state: 'offset',
                net: -10000,
                collected: 250000,
              },
            ],
            totals: { collected: 250000, office_due: 10000, expense: 5000, payout: 0 },
            approved: false,
          },
        };
      return undefined;
    }, '/settle');
    await fireEvent.changeText(await screen.findByLabelText(`BK-1 ${tr('tmSettleExpense')}`), '5000');
    await fireEvent.press(screen.getByRole('button', { name: tr('tmSettleSend') }));
    expect(await screen.findByText(`BK-1 · ${tr('tmSettleNoteBad')}`)).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(`BK-1 ${tr('tmSettleNote')}`), '주차비');
    await fireEvent.press(screen.getByRole('button', { name: tr('tmSettleSend') }));
    // It asks first; nothing is sent until the confirm.
    expect(await screen.findByText(tr('tmSettleSendAsk'))).toBeTruthy();
    expect(at(calls, 'POST /v1/team/settle')).toHaveLength(0);
    const sends = screen.getAllByRole('button', { name: tr('tmSettleSend') });
    await fireEvent.press(sends[sends.length - 1]!);
    await waitFor(() =>
      expect(at(calls, 'POST /v1/team/settle')[0]?.body).toEqual({
        date: day,
        items: [{ booking_id: 'j1', collect: 'leader', expense_amount: 5000, expense_note: '주차비' }],
      }),
    );
    expect(await screen.findByText(tr('tmSettled'))).toBeTruthy();
  });
});

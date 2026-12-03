// Screen-test setup: the app's providers over a fake server, the router from expo-router's testing library.

import { jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';
import type { ComponentType } from 'react';

import { ApiProvider, memoryKeyStore } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';
import { ToastProvider } from '@uzipsa/ui';

import { setDraft } from '../src/draft';
import { setLangStore } from '../src/lang';
import { setPendingStore } from '../src/pending';

initI18n('ko');
// A whole flow renders several screens; the first one in a file also pays for the cold router on a slow disk.
jest.setTimeout(30_000);

export type Answer = { status?: number; body?: unknown; headers?: Record<string, string> } | undefined;
export type Server = (call: FakeCall) => Answer;

export const json = (call: FakeCall) => call.body as Record<string, unknown>;

/** A booking as the server sends it; `over` replaces fields. */
export const booking = (over: Record<string, unknown> = {}) => ({
  id: 'b1',
  number: 'U-1',
  service_code: 'kitchen',
  status: 0,
  visit_date: '2030-01-10',
  start_hour: 9,
  estimate: 45000,
  final_price: null,
  deposit: null,
  discount: null,
  coupon_id: null,
  paid_amount: null,
  address: { road_address: '서울 마포구 월드컵북로 400', detail: '101호' },
  created_at: '2030-01-01T00:00:00Z',
  ...over,
});

export async function setup(
  routes: Record<string, ComponentType>,
  server: Server,
  initialUrl: string,
  { signedIn = true, pendingPay }: { signedIn?: boolean; pendingPay?: Record<string, string> } = {},
) {
  const { api, calls } = fakeApi(server);
  const pending = memoryKeyStore(pendingPay ? { 'customer.pay.pending': JSON.stringify(pendingPay) } : {});
  setPendingStore(pending);
  setLangStore(memoryKeyStore());
  setDraft(null);
  if (signedIn) await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'customer', subject: 's' });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const Layout = () => (
    <ApiProvider api={api}>
      <QueryClientProvider client={queryClient}>
        <ToastProvider>
          <Stack screenOptions={{ headerShown: false }} />
        </ToastProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
  await renderRouter({ _layout: Layout, ...routes }, { initialUrl });
  return { api, calls, queryClient, pending };
}

/** Calls to `method path`, in order. */
export const callsTo = (calls: readonly FakeCall[], method: string, path: string) =>
  calls.filter((c) => c.method === method && c.path === path);

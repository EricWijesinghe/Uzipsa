// Screen test harness: a fake server answering by "METHOD /path", the providers every console screen needs, and
// the Korean copy looked up by key so tests read like the screens.

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react-native';
import type { ReactElement } from 'react';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { i18next, initI18n, type MessageKey } from '@uzipsa/i18n';
import { ToastProvider } from '@uzipsa/ui';

import { StepUpProvider } from '../src/stepup';

initI18n('ko');

export const t = (key: MessageKey, params?: Record<string, string | number>) => i18next.t(key, params ?? {});

export type Answer = { status?: number; body?: unknown; headers?: Record<string, string> };
/** Plain values are 200 bodies; functions answer per call. */
export type Routes = Record<string, unknown>;

export const fail = (status: number, code: string) => () => ({ status, body: { error: { code } } });

/** A route that wants the password again until the step-up token comes along. */
export const needsStepUp =
  (body: unknown = {}) =>
  (c: FakeCall): Answer =>
    c.headers.get('X-Step-Up') === 'su1' ? { body } : { status: 403, body: { error: { code: 'stepup_required' } } };

export const STEP_UP = {
  'POST /v1/auth/staff/step-up': (c: FakeCall) =>
    (c.body as { password: string }).password === 'right'
      ? { body: { stepup_token: 'su1', valid_minutes: 5 } }
      : { status: 400, body: { error: { code: 'wrong_password' } } },
};

export async function mount(ui: ReactElement, routes: Routes, role = 'staff_admin') {
  const { api, calls } = fakeApi((c) => {
    const r = routes[`${c.method} ${c.path}`];
    if (r === undefined) return undefined;
    return typeof r === 'function' ? (r as (c: FakeCall) => Answer | undefined)(c) : { body: r };
  }, 'console');
  await api.session.save({ access_token: 'a', refresh_token: 'r', role, subject: 'me' });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
  await render(
    <ApiProvider api={api}>
      <QueryClientProvider client={client}>
        <ToastProvider>
          <StepUpProvider>{ui}</StepUpProvider>
        </ToastProvider>
      </QueryClientProvider>
    </ApiProvider>,
  );
  return { api, calls };
}

/** Calls to one route, in order. */
export const sent = (calls: FakeCall[], route: string) => calls.filter((c) => `${c.method} ${c.path}` === route);

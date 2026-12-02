import { describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react-native';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';

import Login from '../app/login';
import { sent, t } from './harness';

// The desk app (APP_VARIANT=staff) builds without the admin screens, 내 계정 included.
jest.mock('../src/sections/admin/build', () => ({ ADMIN_BUILD: false }));

initI18n('ko');

async function secondStep(methods: string[]) {
  const { api, calls } = fakeApi(
    (c) =>
      c.path === '/v1/auth/staff/login'
        ? { body: { mfa_required: true, mfa_token: 'm1', methods, enrol: false } }
        : undefined,
    'console',
  );
  await render(
    <ApiProvider api={api}>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <Login />
      </QueryClientProvider>
    </ApiProvider>,
  );
  await fireEvent.changeText(screen.getByLabelText(t('cEmail')), 'a@b.kr');
  await fireEvent.changeText(screen.getByLabelText(t('cPassword')), 'pw');
  await fireEvent.press(screen.getByRole('button', { name: t('cLogin') }));
  expect(await screen.findByText(t('mfSignInTitle'))).toBeTruthy();
  return calls;
}

describe('recovery codes in the desk app', () => {
  it('sends a recovering admin to the web console instead of spending the code', async () => {
    const calls = await secondStep(['totp', 'recovery']);
    await fireEvent.press(screen.getByRole('button', { name: t('mfUseRecovery') }));
    expect(await screen.findByText(t('err_web_only'))).toBeTruthy();
    expect(screen.queryByLabelText(t('mfRecovery'))).toBeNull();
    expect(screen.getByLabelText(t('mfCode'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/auth/staff/login/verify')).toEqual([]);
  });

  it('says so at once when a recovery code is the only factor the app could take', async () => {
    await secondStep(['recovery']);
    expect(await screen.findByText(t('err_web_only'))).toBeTruthy();
    expect(screen.queryByLabelText(t('mfRecovery'))).toBeNull();
  });
});

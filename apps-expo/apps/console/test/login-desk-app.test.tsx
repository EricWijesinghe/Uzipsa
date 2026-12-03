import { describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { router } from 'expo-router';
import type { ReactElement } from 'react';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import Login from '../app/login';
import PasswordWithCode from '../app/password';
import { heldChangeToken } from '../src/pending-change';
import { sent, t } from './harness';

// The desk app (APP_VARIANT=staff) builds without the admin screens, 내 계정 included.
jest.mock('../src/sections/admin/build', () => ({ ADMIN_BUILD: false }));
let mockParams: Record<string, string> = {};
jest.mock('expo-router', () => ({
  Redirect: () => null,
  useLocalSearchParams: () => mockParams,
  router: { push: jest.fn(), replace: jest.fn() },
}));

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
    expectAccessiblePressables();
    expect(screen.queryByLabelText(t('mfRecovery'))).toBeNull();
    expect(screen.getByLabelText(t('mfCode'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/auth/staff/login/verify')).toEqual([]);
  });

  it('says so at once when a recovery code is the only factor the app could take', async () => {
    await secondStep(['recovery']);
    expect(await screen.findByText(t('err_web_only'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByLabelText(t('mfRecovery'))).toBeNull();
  });
});

async function show(ui: ReactElement, answer: Parameters<typeof fakeApi>[0]) {
  const { api, calls } = fakeApi(answer, 'console');
  await render(
    <ApiProvider api={api}>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        {ui}
      </QueryClientProvider>
    </ApiProvider>,
  );
  return calls;
}

describe('a breached password (M10.3)', () => {
  it('after the factor, sends the sign-in to 새 비밀번호 정하기 with the breach text', async () => {
    await show(<Login />, (c) =>
      c.path === '/v1/auth/staff/login'
        ? { body: { mfa_required: true, mfa_token: 'm1', methods: ['totp'], enrol: false } }
        : c.path === '/v1/auth/staff/login/verify'
          ? { body: { password_change_required: true, change_token: 'ct9', reason: 'breached' } }
          : undefined,
    );
    await fireEvent.changeText(screen.getByLabelText(t('cEmail')), 'a@b.kr');
    await fireEvent.changeText(screen.getByLabelText(t('cPassword')), 'pw');
    await fireEvent.press(screen.getByRole('button', { name: t('cLogin') }));
    await fireEvent.changeText(await screen.findByLabelText(t('mfCode')), '123456');
    await fireEvent.press(screen.getByRole('button', { name: t('mfConfirm') }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith('/password?mode=change&reason=breached'));
    expect(heldChangeToken()).toBe('ct9');
    mockParams = { mode: 'change', reason: 'breached' };
    await show(<PasswordWithCode />, () => undefined);
    expect(screen.getByText(t('brChangeBody'))).toBeTruthy();
    mockParams = {};
  });
});

describe('a temporary password', () => {
  it('sends the sign-in to 새 비밀번호 정하기 with the token in memory, not in the address', async () => {
    await show(<Login />, (c) =>
      c.path === '/v1/auth/staff/login' ? { body: { password_change_required: true, change_token: 'ct1' } } : undefined,
    );
    await fireEvent.changeText(screen.getByLabelText(t('cEmail')), 'a@b.kr');
    await fireEvent.changeText(screen.getByLabelText(t('cPassword')), 'Abcd-2345-Efgh-6789');
    await fireEvent.press(screen.getByRole('button', { name: t('cLogin') }));
    await waitFor(() => expect(router.push).toHaveBeenCalledWith('/password?mode=change'));
    expect(heldChangeToken()).toBe('ct1');
  });

  it('says so when it has expired', async () => {
    await show(<Login />, (c) =>
      c.path === '/v1/auth/staff/login'
        ? { status: 401, body: { error: { code: 'temp_password_expired' } } }
        : undefined,
    );
    await fireEvent.changeText(screen.getByLabelText(t('cEmail')), 'a@b.kr');
    await fireEvent.changeText(screen.getByLabelText(t('cPassword')), 'x');
    await fireEvent.press(screen.getByRole('button', { name: t('cLogin') }));
    expect(await screen.findByText(t('err_temp_password_expired'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('sets the new password with a suggestion, then asks for a fresh sign-in', async () => {
    mockParams = { mode: 'change' };
    const calls = await show(<PasswordWithCode />, (c) =>
      c.path === '/v1/auth/staff/password/change'
        ? (c.body as { new_password: string }).new_password.length === 19
          ? { body: { ok: true } }
          : { status: 400, body: { error: { code: 'password_reused' } } }
        : undefined,
    );
    expect(screen.getByText(t('accChangeBody'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('accSuggest') }));
    const field = screen.getByLabelText(t('oaNewPassword'));
    const suggested = String(field.props.value);
    expect(suggested).toMatch(/^([A-HJ-NP-Za-km-z2-9]{4}-){3}[A-HJ-NP-Za-km-z2-9]{4}$/);
    expect(screen.getByText(suggested)).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('accChangeDone'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'POST /v1/auth/staff/password/change')[0]?.body).toEqual({
      change_token: 'ct1',
      new_password: suggested,
    });
    expect(heldChangeToken()).toBeNull();
    mockParams = {};
  });
});

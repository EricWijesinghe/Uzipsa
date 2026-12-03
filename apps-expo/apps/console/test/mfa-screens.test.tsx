import { describe, expect, it } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Slot } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';
import { Text } from 'react-native';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';
import { ToastProvider } from '@uzipsa/ui';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import Login from '../app/login';
import { SecurityCard } from '../src/screens/security';
import { StepUpProvider } from '../src/stepup';
import { mount, sent, t } from './harness';

initI18n('ko');

const TOKENS = { access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' };
const SETUP = { secret: 'JBSWY3DPEHPK3PXP', otpauth_uri: 'otpauth://totp/h:a%40b.kr?secret=JBSWY3DPEHPK3PXP&issuer=h' };

async function login(server: (c: FakeCall) => { status?: number; body: unknown } | undefined) {
  const { api, calls } = fakeApi(server, 'console');
  const Layout = () => (
    <ApiProvider api={api}>
      <QueryClientProvider client={new QueryClient()}>
        <ToastProvider>
          <StepUpProvider>
            <Slot />
          </StepUpProvider>
        </ToastProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
  // Signed in, the page redirects to the landing section: a stand-in screen here.
  await renderRouter(
    { _layout: Layout, login: Login, '[section]': () => <Text>landed</Text> },
    { initialUrl: '/login' },
  );
  await fireEvent.changeText(await screen.findByLabelText(t('cEmail')), 'a@b.kr');
  await fireEvent.changeText(screen.getByLabelText(t('cPassword')), 'pw');
  await fireEvent.press(screen.getByRole('button', { name: t('cLogin') }));
  return { api, calls };
}

describe('two-step sign-in screens', () => {
  it('asks for the authenticator code after the password, and a recovery code on request', async () => {
    const { api, calls } = await login((c) => {
      if (c.path === '/v1/auth/staff/login')
        return { body: { mfa_required: true, mfa_token: 'm1', methods: ['totp', 'recovery'], enrol: false } };
      if (c.path === '/v1/auth/staff/login/verify')
        return (c.body as { code?: string }).code === '123456'
          ? { body: TOKENS }
          : { status: 401, body: { error: { code: 'unauthorized' } } };
      return undefined;
    });
    expect(await screen.findByText(t('mfSignInTitle'))).toBeTruthy();
    expectAccessiblePressables();
    expect(api.session.snapshot().signedIn).toBe(false);

    await fireEvent.press(screen.getByRole('button', { name: t('mfUseRecovery') }));
    await fireEvent.changeText(screen.getByLabelText(t('mfRecovery')), 'AAAA-BBBB');
    await fireEvent.press(screen.getByRole('button', { name: t('mfConfirm') }));
    expect(await screen.findByText(t('mfWrong'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/auth/staff/login/verify').at(-1)?.body).toEqual({
      mfa_token: 'm1',
      recovery_code: 'AAAA-BBBB',
    });

    await fireEvent.press(screen.getByRole('button', { name: t('mfUseCode') }));
    await fireEvent.changeText(screen.getByLabelText(t('mfCode')), '123 456');
    await fireEvent.press(screen.getByRole('button', { name: t('mfConfirm') }));
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(true));
  });

  it('a mandatory set-up shows the key, then the recovery codes once, then signs in', async () => {
    const { api, calls } = await login((c) => {
      if (c.path === '/v1/auth/staff/login')
        return { body: { mfa_required: true, mfa_token: 'm1', methods: [], enrol: true } };
      if (c.path === '/v1/auth/staff/login/totp-setup') return { body: SETUP };
      if (c.path === '/v1/auth/staff/login/totp-enrol')
        return { body: { ...TOKENS, recovery_codes: ['AAAA-BBBB-CCCC-DDDD'] } };
      return undefined;
    });
    expect(await screen.findByText('JBSW Y3DP EHPK 3PXP')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('mfCode')), '654321');
    await fireEvent.press(screen.getByRole('button', { name: t('mfConfirm') }));
    expect(await screen.findByText('AAAA-BBBB-CCCC-DDDD')).toBeTruthy();
    expect(api.session.snapshot().signedIn).toBe(false);
    expect(sent(calls, 'POST /v1/auth/staff/login/totp-enrol')[0]?.body).toEqual({ mfa_token: 'm1', code: '654321' });
    await fireEvent.press(screen.getByRole('button', { name: t('mfRecoverySaved') }));
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(true));
    expect(await screen.findByText('landed')).toBeTruthy();
  });

  it('the security card sets up the authenticator and shows the recovery codes', async () => {
    const status = {
      totp: false,
      passkeys: [],
      recovery_codes_left: 0,
      methods: [],
      required: false,
      passkeys_allowed: true,
      enforced: false,
    };
    const { calls } = await mount(<SecurityCard />, {
      'GET /v1/admin/me/mfa': status,
      'POST /v1/admin/me/mfa/totp/setup': SETUP,
      'POST /v1/admin/me/mfa/totp/enable': { recovery_codes: ['EEEE-FFFF-GGGG-HHHH'] },
    });
    await fireEvent.press(await screen.findByRole('button', { name: t('mfTotpStart') }));
    // No browser passkeys in the test environment: the card says so instead of offering the button.
    expect(screen.getByText(t('mfPasskeyUnsupported'))).toBeTruthy();
    expect(await screen.findByText('JBSW Y3DP EHPK 3PXP')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('mfCode')), '111222');
    await fireEvent.press(screen.getByRole('button', { name: t('mfConfirm') }));
    expect(await screen.findByText('EEEE-FFFF-GGGG-HHHH')).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/me/mfa/totp/enable')[0]?.body).toEqual({ code: '111222' });
  });
});

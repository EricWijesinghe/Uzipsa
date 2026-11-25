import { describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';
import { Pressable, Text } from 'react-native';

import { ApiProvider, unwrap, useApi } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';

import ConsoleLayout from '../app/(console)/_layout';
import SectionPage from '../app/(console)/[section]';
import Index from '../app/index';
import Login from '../app/login';
import { findSection, groupsFor } from '../src/nav';
import { StepUpProvider, useStepUp } from '../src/stepup';

initI18n('ko');

describe('nav', () => {
  it('shows admins every Version 1 section and hides admin-only ones from consultants', () => {
    const admin = groupsFor('staff_admin').flatMap((g) => g.sections.map((sct) => sct.slug));
    expect(admin.slice(0, 4)).toEqual(['inbox', 'schedule', 'pricing', 'banners']);
    const consultant = groupsFor('staff_consultant').flatMap((g) => g.sections.map((sct) => sct.slug));
    expect(consultant).not.toContain('banners');
    expect(consultant).not.toContain('staff');
    expect(findSection('banners', 'staff_consultant')).toBeUndefined();
    expect(admin).not.toContain('partners');
  });
});

describe('login', () => {
  const server = (call: FakeCall) => {
    switch (call.path) {
      case '/v1/auth/staff/login':
        return (call.body as { password: string }).password === 'right'
          ? { body: { access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' } }
          : { status: 401, body: { error: { code: 'unauthorized' } } };
      default:
        return undefined;
    }
  };

  async function setup() {
    const { api, calls } = fakeApi(server, 'console');
    const queryClient = new QueryClient();
    const Layout = () => (
      <ApiProvider api={api}>
        <QueryClientProvider client={queryClient}>
          <Stack screenOptions={{ headerShown: false }} />
        </QueryClientProvider>
      </ApiProvider>
    );
    await renderRouter(
      {
        _layout: Layout,
        index: Index,
        login: Login,
        '(console)/_layout': ConsoleLayout,
        '(console)/[section]': SectionPage,
      },
      { initialUrl: '/' },
    );
    return { api, calls };
  }

  it('signs in with email and password only, then lands on 상담함', async () => {
    const { api, calls } = await setup();
    await fireEvent.changeText(await screen.findByLabelText('이메일'), 'owner@uzipsa.kr');
    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'wrong');
    await fireEvent.press(screen.getByRole('button', { name: '로그인' }));
    expect(await screen.findByText('이메일 또는 비밀번호가 맞지 않아요')).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'right');
    await fireEvent.press(screen.getByRole('button', { name: '로그인' }));

    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(true));
    expect(calls.map((c) => c.path)).toEqual(['/v1/auth/staff/login', '/v1/auth/staff/login']);
    expect(calls.at(-1)?.body).toEqual({ email: 'owner@uzipsa.kr', password: 'right' });
    expect(await screen.findByText('고객과 상담하고, 금액과 날짜를 정해 결제 요청을 보냅니다.')).toBeTruthy();
    expect(screen.getAllByText('상담함').length).toBeGreaterThan(0);
  });
});

describe('step-up', () => {
  function Probe({ onResult }: { onResult: (r: unknown) => void }) {
    const api = useApi();
    const run = useStepUp();
    return (
      <Pressable
        accessibilityRole="button"
        onPress={() =>
          void run(() => unwrap(api.client.GET('/v1/admin/me/account'))).then(onResult, (e: unknown) => onResult(e))
        }
      >
        <Text>sign out everywhere</Text>
      </Pressable>
    );
  }

  it('asks for the password again, retries once with the step-up token, and shows a wrong password', async () => {
    const { api, calls } = fakeApi((call) => {
      if (call.path === '/v1/auth/staff/step-up') {
        return (call.body as { password: string }).password === 'right'
          ? { body: { stepup_token: 'su1', valid_minutes: 5 } }
          : { status: 401, body: { error: { code: 'unauthorized' } } };
      }
      return call.headers.get('X-Step-Up') === 'su1'
        ? { body: { ok: true } }
        : { status: 403, body: { error: { code: 'stepup_required' } } };
    }, 'console');
    await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' });
    const onResult = jest.fn();
    await render(
      <ApiProvider api={api}>
        <StepUpProvider>
          <Probe onResult={onResult} />
        </StepUpProvider>
      </ApiProvider>,
    );
    await fireEvent.press(screen.getByRole('button', { name: 'sign out everywhere' }));
    expect(await screen.findByText('비밀번호로 한 번 더 확인')).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'wrong');
    await fireEvent.press(screen.getByRole('button', { name: '확인하고 계속' }));
    expect(await screen.findByText('비밀번호가 맞지 않아요')).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'right');
    await fireEvent.press(screen.getByRole('button', { name: '확인하고 계속' }));
    await waitFor(() => expect(onResult).toHaveBeenCalledWith({ ok: true }));
    expect(screen.queryByText('비밀번호로 한 번 더 확인')).toBeNull();
    expect(calls.filter((c) => c.path === '/v1/admin/me/account')).toHaveLength(2);
  });
});

import { describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';
import { Dimensions, Pressable, Text } from 'react-native';

import { ApiProvider, secureKeyStore, unwrap, useApi } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { i18next, initI18n } from '@uzipsa/i18n';
import { GlassProvider } from '@uzipsa/ui/src/glass';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import ConsoleLayout from '../app/(console)/_layout';
import SectionPage from '../app/(console)/[section]';
import FirstRun from '../app/first-run';
import Index from '../app/index';
import Login from '../app/login';
import PasswordWithCode from '../app/password';
import ResetPassword from '../app/reset-password';
import { findSection, groupsFor } from '../src/nav';
import { StepUpProvider, useStepUp } from '../src/stepup';

initI18n('ko');

describe('nav', () => {
  it('shows admins every Version 1 section and hides admin-only ones from consultants', () => {
    const admin = groupsFor('staff_admin', { intake_link: true }).flatMap((g) => g.sections.map((sct) => sct.slug));
    expect(admin.slice(0, 5)).toEqual(['home', 'inbox', 'schedule', 'pricing', 'banners']);
    const consultant = groupsFor('staff_consultant').flatMap((g) => g.sections.map((sct) => sct.slug));
    expect(consultant).not.toContain('banners');
    expect(consultant).not.toContain('staff');
    expect(findSection('banners', 'staff_consultant')).toBeUndefined();
    // 기재사항 waits for feature.intake_link in the sidebar; its route stays reachable for the off notice
    const slugs = (f: Record<string, boolean>) =>
      groupsFor('staff_consultant', f).flatMap((g) => g.sections.map((sct) => sct.slug));
    expect(slugs({})).not.toContain('intake');
    expect(slugs({ intake_link: false })).not.toContain('intake');
    expect(slugs({ intake_link: true })).toContain('intake');
    expect(findSection('intake', 'staff_consultant')?.slug).toBe('intake');
    // 더보기 keeps every folded row, in the order of design v1.9 (k00), then the rows it does not draw
    expect(admin.slice(5)).toEqual([
      'quotes',
      'marketing',
      'partners',
      'customers',
      'staff',
      'settlements',
      'finance',
      'subscriptions',
      'account',
      'settings',
      'rules',
      'notify',
      'ops',
      'audit',
      'privacy',
      'renewals',
      'leads',
      'price-matrix',
      'sms',
      'intake',
    ]);
    // Switched-off rows (assignment, field settlement) never reach the main menu
    expect(groupsFor('staff_admin', { team_app: true })[0]?.sections.map((sct) => sct.slug)).toEqual([
      'home',
      'inbox',
      'schedule',
      'pricing',
      'banners',
    ]);
    expect(consultant).not.toContain('finance');
    expect(consultant).not.toContain('sms');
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

  it('signs in with email and password only, then lands on 홈', async () => {
    const { api, calls } = await setup();
    await fireEvent.changeText(await screen.findByLabelText('이메일'), 'owner@uzipsa.kr');
    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'wrong');
    await fireEvent.press(screen.getByRole('button', { name: '로그인' }));
    expect(await screen.findByText('이메일 또는 비밀번호가 맞지 않아요')).toBeTruthy();
    expectAccessiblePressables();

    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'right');
    await fireEvent.press(screen.getByRole('button', { name: '로그인' }));

    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(true));
    // Boot reads the setup state first (no answer -> the login page), then the two sign-in attempts.
    expect(calls[0]?.path).toBe('/v1/setup');
    expect(calls.filter((c) => c.path.startsWith('/v1/auth/')).map((c) => c.path)).toEqual([
      '/v1/auth/staff/login',
      '/v1/auth/staff/login',
    ]);
    expect(calls.filter((c) => c.path === '/v1/auth/staff/login').at(-1)?.body).toEqual({
      email: 'owner@uzipsa.kr',
      password: 'right',
    });
    expect(await screen.findByText('오늘 할 일과 이번 달 숫자를 한눈에 봐요')).toBeTruthy();
    expect(screen.getAllByText('홈').length).toBeGreaterThan(0);
  });
});

describe('shell', () => {
  it('opens the drawer, unfolds 더보기, moves to a section, closes by the labelled scrim and signs out', async () => {
    const { api, calls } = fakeApi(() => ({ body: {} }), 'console');
    await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' });
    const Layout = () => (
      <ApiProvider api={api}>
        <QueryClientProvider client={new QueryClient()}>
          <GlassProvider>
            <Stack screenOptions={{ headerShown: false }} />
          </GlassProvider>
        </QueryClientProvider>
      </ApiProvider>
    );
    await renderRouter(
      {
        _layout: Layout,
        login: Login,
        '(console)/_layout': ConsoleLayout,
        '(console)/[section]': SectionPage,
      },
      { initialUrl: '/inbox' },
    );
    await fireEvent.press(await screen.findByRole('button', { name: '주요 메뉴' }));
    expect(screen.queryByText('파트너')).toBeNull();
    // The in-app transparency switch sits in the rail and turns glass off; the whole row is the control.
    await fireEvent.press(screen.getByRole('switch', { name: '투명 효과 끄기', checked: false }));
    expect(screen.getByRole('switch', { name: '투명 효과 끄기', checked: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: /더보기/ }));
    // The open drawer, 더보기 unfolded: every row, the language, glass and sign-out switches.
    expectAccessiblePressables();
    await fireEvent.press(await screen.findByText('파트너'));
    expect(await screen.findByText('다음 버전에서 열려요.')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('준비 중이에요.')).toBeTruthy();
    // Folded rows point at the previous console, which still has 정산, 서버 업데이트·되돌리기 and the setup wizard.
    expect(screen.getByRole('button', { name: '이전 콘솔 열기' })).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: '주요 메뉴' }));
    await fireEvent.press(screen.getByRole('button', { name: '메뉴 닫기' }));
    expect(screen.queryByRole('button', { name: '메뉴 닫기' })).toBeNull();

    await fireEvent.press(screen.getByRole('button', { name: '주요 메뉴' }));
    await fireEvent.press(screen.getByRole('button', { name: /로그아웃/ }));
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(false));
    expect(calls.find((c) => c.path === '/v1/auth/logout')?.body).toEqual({ refresh_token: 'r' });
    expect(await screen.findByLabelText('이메일')).toBeTruthy();
  });

  it('switches the whole console to English from the language row and keeps the choice', async () => {
    const kept = jest.spyOn(secureKeyStore, 'set').mockResolvedValue(undefined);
    try {
      const { api } = fakeApi(() => ({ body: {} }), 'console');
      await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' });
      const Layout = () => (
        <ApiProvider api={api}>
          <QueryClientProvider client={new QueryClient()}>
            <Stack screenOptions={{ headerShown: false }} />
          </QueryClientProvider>
        </ApiProvider>
      );
      await renderRouter(
        { _layout: Layout, '(console)/_layout': ConsoleLayout, '(console)/[section]': SectionPage },
        { initialUrl: '/inbox' },
      );
      await fireEvent.press(await screen.findByRole('button', { name: '주요 메뉴' }));
      await fireEvent.press(screen.getByRole('button', { name: '언어' }));
      expect(await screen.findByRole('button', { name: 'Language' })).toBeTruthy();
      expect(screen.getByText('한국어')).toBeTruthy();
      // A phone keeps it in SecureStore (no localStorage there), read back at the next start.
      expect(kept).toHaveBeenCalledWith('uzipsa.console.lang', 'en');
      await fireEvent.press(screen.getByRole('button', { name: 'Language' }));
      expect(await screen.findByRole('button', { name: '언어' })).toBeTruthy();
      expect(kept).toHaveBeenLastCalledWith('uzipsa.console.lang', 'ko');
    } finally {
      kept.mockRestore();
      await act(() => i18next.changeLanguage('ko'));
    }
  });

  it('swaps the rail for the top bar across the breakpoint with a fade, not a cut', async () => {
    const narrow = Dimensions.get('window');
    Dimensions.set({ window: { ...narrow, width: 1280 } });
    try {
      const { api } = fakeApi(() => ({ body: {} }), 'console');
      await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' });
      const Layout = () => (
        <ApiProvider api={api}>
          <QueryClientProvider client={new QueryClient()}>
            <Stack screenOptions={{ headerShown: false }} />
          </QueryClientProvider>
        </ApiProvider>
      );
      await renderRouter(
        { _layout: Layout, '(console)/_layout': ConsoleLayout, '(console)/[section]': SectionPage },
        { initialUrl: '/inbox' },
      );
      const glassOff = { name: '투명 효과 끄기', includeHiddenElements: true };
      expect(await screen.findByRole('switch', { name: '투명 효과 끄기' })).toBeTruthy();
      expectAccessiblePressables();
      expect(screen.queryByRole('button', { name: '주요 메뉴' })).toBeNull();

      await act(() => Dimensions.set({ window: narrow }));
      expect(screen.getByRole('button', { name: '주요 메뉴' })).toBeTruthy();
      // The rail is still there while it fades, out of reach of taps and screen readers.
      expect(screen.queryByRole('switch', { name: '투명 효과 끄기' })).toBeNull();
      expect(screen.getByRole('switch', glassOff)).toBeTruthy();
      await waitFor(() => expect(screen.queryByRole('switch', glassOff)).toBeNull());
    } finally {
      Dimensions.set({ window: narrow });
    }
  });

  it.each([
    ['홈', undefined, '오늘 할 일과 이번 달 숫자를 한눈에 봐요'],
    [
      '상담함 when 운영 규칙 says the console opens there',
      'inbox',
      '고객과 상담하고, 금액과 날짜를 정해 결제 요청을 보냅니다.',
    ],
  ])('sends an unknown section to %s', async (_name, consoleHome, hint) => {
    const { api } = fakeApi(
      (c) =>
        c.path === '/v1/admin/dashboard' && consoleHome
          ? { body: { unread_threads: 0, console_home: consoleHome } }
          : undefined,
      'console',
    );
    await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_consultant', subject: 'u2' });
    const Layout = () => (
      <ApiProvider api={api}>
        <QueryClientProvider client={new QueryClient()}>
          <Stack screenOptions={{ headerShown: false }} />
        </QueryClientProvider>
      </ApiProvider>
    );
    await renderRouter(
      { _layout: Layout, '(console)/_layout': ConsoleLayout, '(console)/[section]': SectionPage },
      { initialUrl: '/banners' },
    );
    expect(await screen.findByText(hint)).toBeTruthy();
    expectAccessiblePressables();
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
          : { status: 400, body: { error: { code: 'wrong_password' } } };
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
    expectAccessiblePressables();

    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'wrong');
    await fireEvent.press(screen.getByRole('button', { name: '확인하고 계속' }));
    expect(await screen.findByText('비밀번호가 맞지 않아요')).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'right');
    await fireEvent.press(screen.getByRole('button', { name: '확인하고 계속' }));
    await waitFor(() => expect(onResult).toHaveBeenCalledWith({ ok: true }));
    expect(screen.queryByText('비밀번호로 한 번 더 확인')).toBeNull();
    expect(calls.filter((c) => c.path === '/v1/admin/me/account')).toHaveLength(2);
  });

  it('opens fresh after a cancel, and Enter in the fading dialog sends nothing', async () => {
    const { api, calls } = fakeApi(
      (call) =>
        call.path === '/v1/auth/staff/step-up'
          ? { status: 400, body: { error: { code: 'wrong_password' } } }
          : { status: 403, body: { error: { code: 'stepup_required' } } },
      'console',
    );
    await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' });
    await render(
      <ApiProvider api={api}>
        <StepUpProvider>
          <Probe onResult={jest.fn()} />
        </StepUpProvider>
      </ApiProvider>,
    );
    const stepUps = () => calls.filter((c) => c.path === '/v1/auth/staff/step-up').length;
    await fireEvent.press(screen.getByRole('button', { name: 'sign out everywhere' }));
    await fireEvent.changeText(await screen.findByLabelText('비밀번호'), 'wrong');
    await fireEvent.press(screen.getByRole('button', { name: '확인하고 계속' }));
    expect(await screen.findByText('비밀번호가 맞지 않아요')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'typed');

    await fireEvent.press(screen.getByRole('button', { name: '취소' }));
    const field = screen.getByLabelText('비밀번호', { includeHiddenElements: true });
    await fireEvent(field, 'submitEditing');
    expect(stepUps()).toBe(1);
    // Gone once faded: the typed password does not stay behind.
    await waitFor(() => expect(screen.queryByLabelText('비밀번호', { includeHiddenElements: true })).toBeNull());

    await fireEvent.press(screen.getByRole('button', { name: 'sign out everywhere' }));
    expect((await screen.findByLabelText('비밀번호')).props.value).toBe('');
    expect(screen.queryByText('비밀번호가 맞지 않아요')).toBeNull();
  });

  it('Escape while the password is being checked neither closes the dialog nor drops the step-up', async () => {
    const { api } = fakeApi(
      (call) =>
        call.path === '/v1/auth/staff/step-up'
          ? { body: { stepup_token: 'su1', valid_minutes: 5 } }
          : call.headers.get('X-Step-Up') === 'su1'
            ? { body: { ok: true } }
            : { status: 403, body: { error: { code: 'stepup_required' } } },
      'console',
    );
    await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' });
    // The step-up answer waits until the test lets it through, so Escape lands while the dialog is busy.
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    const slow = {
      ...api,
      request: async (path: string, init?: RequestInit, ms?: number) => {
        if (path === '/v1/auth/staff/step-up') await gate;
        return api.request(path, init, ms);
      },
    };
    const onResult = jest.fn();
    await render(
      <ApiProvider api={slow}>
        <StepUpProvider>
          <Probe onResult={onResult} />
        </StepUpProvider>
      </ApiProvider>,
    );
    await fireEvent.press(screen.getByRole('button', { name: 'sign out everywhere' }));
    await fireEvent.changeText(await screen.findByLabelText('비밀번호'), 'right');
    await fireEvent.press(screen.getByRole('button', { name: '확인하고 계속' }));
    // Escape on the web, Android back: bubbles from the title up to the dialog's Modal.
    await fireEvent(screen.getByText('비밀번호로 한 번 더 확인'), 'requestClose');
    expect(screen.getByText('비밀번호로 한 번 더 확인')).toBeTruthy();

    await act(async () => release());
    await waitFor(() => expect(onResult).toHaveBeenCalledWith({ ok: true }));
  });
});

describe('first run and passwords with a code', () => {
  async function boot(route: (call: FakeCall) => { status?: number; body?: unknown } | undefined) {
    const { api, calls } = fakeApi(route, 'console');
    const Layout = () => (
      <ApiProvider api={api}>
        <QueryClientProvider client={new QueryClient()}>
          <Stack screenOptions={{ headerShown: false }} />
        </QueryClientProvider>
      </ApiProvider>
    );
    await renderRouter(
      {
        _layout: Layout,
        index: Index,
        login: Login,
        'first-run': FirstRun,
        password: PasswordWithCode,
        'reset-password': ResetPassword,
        '(console)/_layout': ConsoleLayout,
        '(console)/[section]': SectionPage,
      },
      { initialUrl: '/' },
    );
    return { api, calls };
  }

  it('a server with no owner opens the first-run form, which creates the owner and signs in', async () => {
    const { api, calls } = await boot((call) => {
      if (call.path === '/v1/setup') return { body: { needs_admin: true } };
      if (call.path === '/v1/setup/admin') {
        return (call.body as { code: string }).code === 'right-code'
          ? { body: {} }
          : { status: 403, body: { error: { code: 'forbidden' } } };
      }
      if (call.path === '/v1/auth/staff/login') {
        return { body: { access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' } };
      }
      return { body: [] };
    });
    expect(await screen.findByText('환영합니다! 사장님 계정을 만들어 주세요')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText('설치 코드'), 'wrong');
    await fireEvent.changeText(screen.getByLabelText('이름'), '사장');
    await fireEvent.changeText(screen.getByLabelText('이메일'), 'owner@uzipsa.kr');
    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'short');
    await fireEvent.press(screen.getByRole('button', { name: '계정 만들고 시작하기' }));
    expect(await screen.findByText('비밀번호는 12자 이상이어야 해요')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('비밀번호'), 'a-long-password');
    await fireEvent.press(screen.getByRole('button', { name: '계정 만들고 시작하기' }));
    expect(await screen.findByText('설치 코드가 맞지 않아요')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('설치 코드'), 'right-code');
    await fireEvent.press(screen.getByRole('button', { name: '계정 만들고 시작하기' }));
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(true));
    expect(
      calls.find((c) => c.path === '/v1/setup/admin' && (c.body as { code: string }).code === 'right-code')?.body,
    ).toEqual({
      code: 'right-code',
      name: '사장',
      email: 'owner@uzipsa.kr',
      password: 'a-long-password',
    });
  });

  it('login links to the reset link page, then the code page, which also offers the owner reset with a server code', async () => {
    const { calls } = await boot((call) => {
      if (call.path === '/v1/auth/staff/owner-reset') return { status: 401, body: { error: { code: 'unauthorized' } } };
      if (call.path === '/v1/auth/staff/code/redeem') return { body: {} };
      return undefined;
    });
    // Design k01: one 비밀번호를 잊었어요 under the button, to the reset link page (k01a); 인증번호가 있어요 goes on to
    // the code page, which links on to the server-code reset.
    expect(await screen.findByText('직원 계정으로 로그인하세요.')).toBeTruthy();
    await fireEvent.press(await screen.findByRole('button', { name: '비밀번호를 잊었어요' }));
    expect(await screen.findByRole('button', { name: '재설정 링크 보내기' })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '인증번호가 있어요' }));
    await fireEvent.press(await screen.findByRole('button', { name: '서버 코드로 비밀번호 재설정' }));
    await fireEvent.changeText(await screen.findByLabelText('이메일'), 'owner@uzipsa.kr');
    await fireEvent.changeText(screen.getByLabelText('서버 코드'), 'ABC123');
    await fireEvent.changeText(screen.getByLabelText('새 비밀번호'), 'short');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('비밀번호는 12자 이상이어야 해요')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText('새 비밀번호'), 'a-long-password');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('코드가 맞지 않거나 기간이 지났어요')).toBeTruthy();
    expect(calls.find((c) => c.path === '/v1/auth/staff/owner-reset')?.body).toEqual({
      email: 'owner@uzipsa.kr',
      code: 'ABC123',
      new_password: 'a-long-password',
    });

    await fireEvent.press(screen.getByRole('button', { name: '로그인으로 돌아가기' }));
    await fireEvent.press(await screen.findByRole('button', { name: '비밀번호를 잊었어요' }));
    await fireEvent.press(await screen.findByRole('button', { name: '인증번호가 있어요' }));
    await fireEvent.changeText(await screen.findByLabelText('휴대폰 번호'), '010-1234-5678');
    await fireEvent.changeText(screen.getByLabelText('인증번호'), '482913');
    await fireEvent.changeText(screen.getByLabelText('새 비밀번호'), 'a-long-password');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('비밀번호를 정했어요. 로그인해 주세요.')).toBeTruthy();
    expect(calls.find((c) => c.path === '/v1/auth/staff/code/redeem')?.body).toEqual({
      phone: '01012345678',
      code: '482913',
      password: 'a-long-password',
    });
  });
});

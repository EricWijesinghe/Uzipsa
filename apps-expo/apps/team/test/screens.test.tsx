import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';

import { ApiProvider, memoryKeyStore } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';
import { ToastProvider } from '@uzipsa/ui';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import TabsLayout from '../app/(tabs)/_layout';
import Crew from '../app/(tabs)/crew';
import Chat from '../app/(tabs)/chat';
import Jobs from '../app/(tabs)/jobs';
import Me from '../app/(tabs)/me';
import More from '../app/(tabs)/more';
import Notices from '../app/(tabs)/notices';
import Settle from '../app/(tabs)/settle';
import Stats from '../app/(tabs)/stats';
import Vault from '../app/(tabs)/vault';
import Index from '../app/index';
import JobDetail from '../app/job/[id]';
import SignIn from '../app/sign-in';
import { kstDate } from '../src/jobs';
import { GLASS_KEY, GlassPrefProvider, LANG_KEY, setAppStore } from '../src/store';

initI18n('ko');
jest.setTimeout(30_000);

type Answer = { status?: number; body?: unknown } | undefined;

const tokens = (role: string) => ({
  access_token: 'a1',
  refresh_token: 'r1',
  role,
  subject: 's1',
  status: 'signed_in',
});

const job = (over: Record<string, unknown> = {}) => ({
  id: 'j1',
  number: 'BK2601-00001',
  service_code: 'kitchen',
  visit_date: '2030-01-10',
  start_hour: 9,
  minutes: 120,
  status: 2,
  balance_paid: false,
  entry_code_set: true,
  customer_open: true,
  customer_name: '김지은',
  customer_phone: '01012345678',
  address: { road_address: '서울 강남구 테헤란로 1', detail: '101동 101호' },
  visit_notes: { request: '주차는 지하 2층' },
  ...over,
});

let store = memoryKeyStore();

async function setup(server: (c: FakeCall) => Answer, initialUrl: string, role: string | null) {
  const { api, calls } = fakeApi(server, 'team');
  if (role) await api.session.save(tokens(role));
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
      index: Index,
      'sign-in': SignIn,
      '(tabs)/_layout': TabsLayout,
      '(tabs)/jobs': Jobs,
      '(tabs)/crew': Crew,
      '(tabs)/me': Me,
      '(tabs)/stats': Stats,
      '(tabs)/chat': Chat,
      '(tabs)/notices': Notices,
      '(tabs)/more': More,
      '(tabs)/settle': Settle,
      '(tabs)/vault': Vault,
      'job/[id]': JobDetail,
    },
    { initialUrl },
  );
  return { api, calls };
}

const route = (c: FakeCall) => `${c.method} ${c.path}`;

beforeEach(() => {
  store = memoryKeyStore();
  setAppStore(store);
});

describe('sign-in', () => {
  it('waits on a new phone until it is approved, then opens the jobs', async () => {
    let approved = false;
    const { calls } = await setup(
      (c) => {
        switch (route(c)) {
          case 'POST /v1/auth/otp':
            return { body: { dev_code: '123456' } };
          case 'POST /v1/team/auth/verify':
            return { status: 202, body: { status: 'pending', claim_token: 'ct', request_id: 'req1' } };
          case 'POST /v1/team/auth/claim':
            return approved ? { body: tokens('pro') } : { status: 202, body: { status: 'pending' } };
          case 'GET /v1/me/capabilities':
            return { body: { actor: 'team_leader', capabilities: {} } };
          case 'GET /v1/team/jobs':
            return { body: [] };
          case 'GET /v1/team/devices':
            return { body: [] };
          default:
            return undefined;
        }
      },
      '/sign-in',
      null,
    );
    await fireEvent.changeText(await screen.findByLabelText('휴대폰 번호'), '010-1234-5678');
    await fireEvent.press(screen.getByRole('button', { name: '인증번호 받기' }));
    await fireEvent.press(await screen.findByRole('button', { name: '로그인' }));
    expect(await screen.findByText('이 휴대폰의 승인을 기다려요')).toBeTruthy();
    expectAccessiblePressables();
    const verify = calls.find((c) => c.path === '/v1/team/auth/verify');
    expect(verify?.body).toMatchObject({ phone: '010-1234-5678', code: '123456' });
    expect((verify?.body as { device_id: string }).device_id).toBe(store.data.get('team.device'));

    await fireEvent.press(screen.getByRole('button', { name: '승인됐는지 확인' }));
    expect(await screen.findByText('아직 승인 전이에요')).toBeTruthy();
    approved = true;
    await fireEvent.press(screen.getByRole('button', { name: '승인됐는지 확인' }));
    expect(await screen.findByText('배정된 작업이 없어요')).toBeTruthy();
  });

  it('stops waiting and says so when the request was turned down or expired', async () => {
    let claims = 0;
    await setup(
      (c) => {
        switch (route(c)) {
          case 'POST /v1/auth/otp':
            return { body: { dev_code: '123456' } };
          case 'POST /v1/team/auth/verify':
            return { status: 202, body: { status: 'pending', claim_token: 'ct', request_id: 'req1' } };
          case 'POST /v1/team/auth/claim':
            claims += 1;
            return { status: 404, body: { error: { code: 'not_found' } } };
          default:
            return undefined;
        }
      },
      '/sign-in',
      null,
    );
    await fireEvent.changeText(await screen.findByLabelText('휴대폰 번호'), '01012345678');
    await fireEvent.press(screen.getByRole('button', { name: '인증번호 받기' }));
    await fireEvent.press(await screen.findByRole('button', { name: '로그인' }));
    await fireEvent.press(await screen.findByRole('button', { name: '승인됐는지 확인' }));
    expect(
      await screen.findByText('승인 요청이 거절됐거나 하루가 지났어요. 처음부터 다시 로그인해 주세요.'),
    ).toBeTruthy();
    expect(screen.getByRole('button', { name: '인증번호 받기' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: '승인됐는지 확인' })).toBeNull();
    expect(claims).toBe(1);
  });

  it('keeps the device key the server binds the phone with', async () => {
    await setup(
      (c) => {
        switch (route(c)) {
          case 'POST /v1/auth/otp':
            return { body: { dev_code: '123456' } };
          case 'POST /v1/team/auth/verify':
            return { body: { ...tokens('pro'), device_key: 'dk1' } };
          case 'GET /v1/me/capabilities':
            return { body: { actor: 'team_leader', capabilities: {} } };
          case 'GET /v1/team/jobs':
            return { body: [] };
          default:
            return undefined;
        }
      },
      '/sign-in',
      null,
    );
    await fireEvent.changeText(await screen.findByLabelText('휴대폰 번호'), '01012345678');
    await fireEvent.press(screen.getByRole('button', { name: '인증번호 받기' }));
    await fireEvent.press(await screen.findByRole('button', { name: '로그인' }));
    expect(await screen.findByText('배정된 작업이 없어요')).toBeTruthy();
    expectAccessiblePressables();
    expect(store.data.get('team.device_key')).toBe('dk1');
  });

  it('shows why a phone cannot sign in', async () => {
    await setup(
      (c) => {
        if (route(c) === 'POST /v1/auth/otp') return { body: { dev_code: '123456' } };
        if (route(c) === 'POST /v1/team/auth/verify')
          return { status: 409, body: { error: { code: 'not_team_member' } } };
        return undefined;
      },
      '/sign-in',
      null,
    );
    await fireEvent.changeText(await screen.findByLabelText('휴대폰 번호'), '01012345678');
    await fireEvent.press(screen.getByRole('button', { name: '인증번호 받기' }));
    await fireEvent.press(await screen.findByRole('button', { name: '로그인' }));
    expect(await screen.findByText('사무실에 팀장이나 팀원으로 등록된 번호가 아니에요.')).toBeTruthy();
    expectAccessiblePressables();
  });
});

describe('leader screens', () => {
  const server = (c: FakeCall): Answer => {
    switch (route(c)) {
      case 'GET /v1/me/capabilities':
        return { body: { actor: 'team_leader', capabilities: {} } };
      case 'GET /v1/team/jobs':
        return {
          body: [
            job(),
            job({
              id: 'j2',
              customer_open: false,
              customer_name: '박*수',
              customer_phone: null,
              address: null,
              visit_notes: null,
            }),
          ],
        };
      case 'GET /v1/team/jobs/j1':
        return { body: job() };
      case 'GET /v1/team/jobs/j1/entry-code':
        return { body: { entry_code: '1234#' } };
      default:
        return undefined;
    }
  };

  it('lists jobs with the customer only where the server opened it, and opens the door code on demand', async () => {
    const { calls } = await setup(server, '/', 'pro');
    expect(await screen.findByText('김지은')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('박*수')).toBeTruthy();
    expect(screen.getByText('서울 강남구 테헤란로 1 101동 101호')).toBeTruthy();
    expect(screen.getByText('고객 정보는 방문 전날 18시부터 보여요')).toBeTruthy();
    expect(calls.some((c) => c.path.endsWith('/entry-code'))).toBe(false);

    await fireEvent.press(screen.getByText('김지은'));
    expect(await screen.findByText('주차는 지하 2층')).toBeTruthy();
    expect(screen.getByRole('button', { name: '전화' })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '공동현관 비밀번호 보기' }));
    expect(await screen.findByText('1234#')).toBeTruthy();
  });
});

describe('worker and devices', () => {
  it('hides the jobs tab from a worker and moves the sign-in to a waiting phone', async () => {
    let moved = false;
    const { api, calls } = await setup(
      (c) => {
        switch (route(c)) {
          case 'GET /v1/me/capabilities':
            return { body: { actor: 'worker', capabilities: {} } };
          case 'GET /v1/team/worker/me':
            return { body: { id: 'm1', name: '박작업', phone: '01011112222', approved: true } };
          case 'GET /v1/team/devices':
            return {
              body: [
                {
                  id: 'd2',
                  label: 'android 35',
                  status: 'pending',
                  approved_via: null,
                  created_at: 'x',
                  approved_at: null,
                },
                {
                  id: 'd1',
                  label: 'android 34',
                  status: 'active',
                  approved_via: 'first',
                  created_at: 'x',
                  approved_at: 'x',
                },
              ],
            };
          case 'POST /v1/team/devices/d2/approve':
            moved = true;
            return { body: { ok: true } };
          case 'POST /v1/auth/logout':
            return { body: { ok: true } };
          default:
            return undefined;
        }
      },
      '/',
      'member',
    );
    await store.set('team.device_key', 'dk-old');
    expect(await screen.findByText('박작업')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText('작업')).toBeNull();
    expect(screen.getByText('android 34')).toBeTruthy();

    // Glass is on from the start (m36); the switch turns it off and the phone keeps that.
    expect(screen.getByLabelText('투명 효과').props.value).toBe(true);
    await fireEvent(screen.getByLabelText('투명 효과'), 'valueChange', false);
    await waitFor(() => expect(store.data.get(GLASS_KEY)).toBe('0'));

    // 언어: one tap turns every screen English and the phone keeps it; the next tap brings Korean back.
    await fireEvent.press(screen.getByRole('button', { name: '언어, 한국어' }));
    expect(await screen.findByRole('button', { name: 'Language, English' })).toBeTruthy();
    expect(screen.getByText('Glass effect')).toBeTruthy();
    await waitFor(() => expect(store.data.get(LANG_KEY)).toBe('en'));
    await fireEvent.press(screen.getByRole('button', { name: 'Language, English' }));
    expect(await screen.findByRole('button', { name: '언어, 한국어' })).toBeTruthy();
    await waitFor(() => expect(store.data.get(LANG_KEY)).toBe('ko'));

    await fireEvent.press(screen.getByRole('button', { name: '새 휴대폰으로 옮기기' }));
    const buttons = await screen.findAllByRole('button', { name: '새 휴대폰으로 옮기기' });
    await fireEvent.press(buttons[buttons.length - 1]!);
    await waitFor(() => expect(moved).toBe(true));
    expect(calls.find((c) => c.path === '/v1/team/devices/d2/approve')?.headers.get('x-team-device-key')).toBe(
      'dk-old',
    );
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(false));
    expect(calls.some((c) => c.path === '/v1/auth/logout')).toBe(true);
    expect(await screen.findByText('팀장·팀원 로그인')).toBeTruthy();
  });
});

describe('worker pool (근무)', () => {
  const offered = {
    id: 5,
    date: '2099-01-02',
    leader_name: '한빛',
    team_name: '',
    leader_phone: '01011112222',
    status: 'pending',
    reject_reason: null,
    wage: 130000,
  };

  it('lets a worker accept a pending offer', async () => {
    const { calls } = await setup(
      (c) => {
        switch (route(c)) {
          case 'GET /v1/me/capabilities':
            return { body: { actor: 'worker', capabilities: {} } };
          case 'GET /v1/team/worker/days':
            return { body: { days: [offered], days_off: [] } };
          case 'POST /v1/team/worker/days/5/accept':
            return { body: { id: 5, status: 'accepted' } };
          default:
            return undefined;
        }
      },
      '/crew',
      'member',
    );
    expect(await screen.findByText('01.02 한빛 팀장')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('전날 23시까지 응답이 없으면 수락으로 처리돼요.')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '수락' }));
    await waitFor(() => expect(calls.some((c) => route(c) === 'POST /v1/team/worker/days/5/accept')).toBe(true));
  });

  it('lets a leader propose a free worker for tomorrow', async () => {
    const { calls } = await setup(
      (c) => {
        switch (route(c)) {
          case 'GET /v1/me/capabilities':
            return { body: { actor: 'team_leader', capabilities: {} } };
          case 'GET /v1/team/crew':
            return { body: { days: [], requests: [] } };
          case 'GET /v1/team/crew/available':
            return { body: { date: 'x', workers: [{ id: 'm2', name: '박작업' }] } };
          case 'POST /v1/team/crew/requests':
            return { status: 201, body: { id: 1, status: 'open' } };
          default:
            return undefined;
        }
      },
      '/crew',
      'pro',
    );
    await fireEvent.press(await screen.findByRole('button', { name: '인력 요청' }));
    await fireEvent.press(await screen.findByRole('button', { name: '박작업' }));
    await fireEvent.press(screen.getByRole('button', { name: '요청 보내기' }));
    await waitFor(() => expect(calls.some((c) => route(c) === 'POST /v1/team/crew/requests')).toBe(true));
    const sent = calls.find((c) => route(c) === 'POST /v1/team/crew/requests');
    expect(sent?.body).toEqual({ date: kstDate(Date.now(), 1), member_id: 'm2' });
  });
});

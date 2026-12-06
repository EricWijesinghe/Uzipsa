import { describe, expect, it } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, screen, waitFor } from '@testing-library/react-native';
import { router, Stack, useRouter } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';
import { useState } from 'react';
import { Pressable, Text } from 'react-native';

import { ApiProvider, useApi } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';

import Bookings from '../app/(tabs)/bookings';
import Chat from '../app/(tabs)/chat';
import More from '../app/(tabs)/more';
import Home from '../app/(tabs)/index';
import ScopeScreen from '../app/scope';
import ServiceScreen from '../app/service/[code]';
import SignIn from '../app/sign-in';
import { requireSignIn } from '../src/sign-in';

initI18n('ko');

const SERVICES = [
  {
    code: 'aircon',
    pricing: {
      type: 'unit',
      units: [
        { label_key: 'stand', minutes: 90, price: 90_000 },
        { label_key: 'ceiling', minutes: 120, price: 130_000 },
      ],
    },
  },
  {
    code: 'sofa',
    pricing: {
      type: 'counts',
      multi_discount_bps: 1000,
      units: [
        { label_key: 'seat_1_2', minutes: 40, price: 79_000 },
        { label_key: 'seat_3', minutes: 90, price: 99_000 },
      ],
    },
  },
  { code: 'move_in', pricing: { type: 'fixed', price: 300_000, minutes: 240 } },
];

function server(opts: { isNew?: boolean; name?: string | null; groups?: 'down' | 'error' } = {}) {
  let named = false; // the server issues the welcome pack when the first name is saved
  return (call: FakeCall) => {
    switch (`${call.method} ${call.path}`) {
      case 'GET /v1/services':
        return { body: SERVICES };
      case 'GET /v1/service-groups':
        return opts.groups === 'error' ? { status: 500, body: { error: { code: 'internal' } } } : { body: {} };
      case 'GET /v1/content':
        return { body: [] };
      case 'POST /v1/auth/otp':
        return { body: { dev_code: '111222' } };
      case 'POST /v1/auth/verify':
        return {
          body: { access_token: 'a', refresh_token: 'r', role: 'customer', subject: 's', is_new: opts.isNew ?? false },
        };
      case 'GET /v1/me':
        return { body: { name: opts.name ?? null } };
      case 'PATCH /v1/me':
        named = true;
        return { body: {} };
      case 'GET /v1/me/coupons':
        return {
          body: named ? [{ id: 'w1', name: 'welcome_any', amount: 15_000, expires_at: '2099-01-01T00:00:00Z' }] : [],
        };
      default:
        return undefined;
    }
  };
}

/** A screen that asks for sign-in and shows what the sheet reported back. */
function Probe() {
  const api = useApi();
  const nav = useRouter();
  const [result, setResult] = useState('waiting');
  return (
    <Pressable
      accessibilityRole="button"
      onPress={() => void requireSignIn(nav, api.session, 'book').then((ok) => setResult(String(ok)))}
    >
      <Text>{`probe ${result}`}</Text>
    </Pressable>
  );
}

async function setup(initialUrl: string, opts: Parameters<typeof server>[0] = {}, signedIn = false) {
  const { api, calls } = fakeApi(server(opts));
  if (signedIn) await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'customer', subject: 's' });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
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
      index: Home,
      probe: Probe,
      bookings: Bookings,
      chat: Chat,
      more: More,
      scope: ScopeScreen,
      'service/[code]': ServiceScreen,
      'sign-in': SignIn,
    },
    { initialUrl },
  );
  return { api, calls };
}

async function signInWithCode() {
  await fireEvent.changeText(await screen.findByLabelText('휴대폰 번호를 알려 주세요'), '01012345678');
  await fireEvent.press(screen.getByRole('checkbox', { name: /^이용약관 동의, 필수/ }));
  await fireEvent.press(screen.getByRole('checkbox', { name: /^개인정보 수집·이용 동의, 필수/ }));
  await fireEvent.press(screen.getByRole('button', { name: '인증번호 받기' }));
  expect(await screen.findByDisplayValue('111222')).toBeTruthy();
  await fireEvent.press(screen.getByRole('button', { name: '확인' }));
}

describe('sign-in for a new account', () => {
  it('reports signed in even when the name step is closed', async () => {
    const { api } = await setup('/probe', { isNew: true });
    await fireEvent.press(screen.getByText('probe waiting'));
    await signInWithCode();
    expect(await screen.findByLabelText('이름')).toBeTruthy();
    await act(() => router.back());
    expect(await screen.findByText('probe true')).toBeTruthy();
    expect(api.session.snapshot().signedIn).toBe(true);
  });

  it('a returning member goes straight back', async () => {
    await setup('/probe');
    await fireEvent.press(screen.getByText('probe waiting'));
    await signInWithCode();
    expect(await screen.findByText('probe true')).toBeTruthy();
  });

  it('closing the sheet before the code keeps the guest a guest', async () => {
    await setup('/probe');
    await fireEvent.press(screen.getByText('probe waiting'));
    await screen.findByLabelText('휴대폰 번호를 알려 주세요');
    await act(() => router.back());
    expect(await screen.findByText('probe false')).toBeTruthy();
  });

  it('더보기 asks a member without a name, and saves it', async () => {
    const { calls } = await setup('/more', { name: null }, true);
    await fireEvent.press(await screen.findByText('이름을 알려 주세요'));
    await fireEvent.changeText(await screen.findByLabelText('이름'), '김우집');
    await fireEvent.press(screen.getByRole('button', { name: '시작하기' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PATCH' && c.path === '/v1/me')).toBe(true));
    expect(calls.find((c) => c.method === 'PATCH')?.body).toMatchObject({ name: '김우집' });
    // The welcome pack issued with the name shows at once, not 0장 until the next start.
    expect(await screen.findByText('1장')).toBeTruthy();
  });

  it('더보기 does not ask a member who has a name, and signs out', async () => {
    const { api } = await setup('/more', { name: '김우집' }, true);
    await fireEvent.press(await screen.findByText('로그아웃'));
    // Signing out asks first; the dialog's 로그아웃 confirms.
    const confirm = await screen.findAllByRole('button', { name: '로그아웃' });
    await fireEvent.press(confirm[confirm.length - 1]!);
    expect(screen.queryByText('이름을 알려 주세요')).toBeNull();
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(false));
  });
});

describe('guest tabs', () => {
  it('내 예약 shows the Version 1 steps and leads to the services', async () => {
    await setup('/bookings');
    expect(await screen.findByText('예약은 이렇게 진행돼요')).toBeTruthy();
    for (const step of ['상담 신청', '금액·날짜 안내', '결제하면 확정', '방문', '후기']) {
      expect(screen.getByText(step)).toBeTruthy();
    }
    await fireEvent.press(screen.getByRole('button', { name: '서비스 둘러보기' }));
    expect(await screen.findByText('전체')).toBeTruthy();
  });

  it('채팅 asks a guest to sign in', async () => {
    await setup('/chat');
    await fireEvent.press(await screen.findByRole('button', { name: '상담원과 대화하기 (로그인 필요)' }));
    expect(await screen.findByLabelText('휴대폰 번호를 알려 주세요')).toBeTruthy();
  });

  it('a member sees the support hours and the new chat button', async () => {
    await setup('/chat', {}, true);
    expect(await screen.findByText(/상담 가능 시간/)).toBeTruthy();
    expect(screen.getByRole('button', { name: '새 상담' })).toBeTruthy();
  });
});

describe('service detail', () => {
  it('a unit service shows each option with its price and switches the estimate', async () => {
    await setup('/service/aircon');
    expect(await screen.findByText('스탠드 1대')).toBeTruthy();
    expect(screen.getByText('어떤 에어컨인가요?')).toBeTruthy();
    expect(screen.getByText('90,000원 · 약 1시간 30분')).toBeTruthy();
    expect(screen.getByText('90,000원')).toBeTruthy(); // the bottom bar
    expect(screen.getByRole('radio', { name: /^스탠드 1대/ }).props.accessibilityState).toMatchObject({
      checked: true,
    });
    await fireEvent.press(screen.getByText('천장형 1대'));
    expect(screen.getByText('130,000원')).toBeTruthy();
    expect(screen.getByRole('button', { name: '상담 신청' })).toBeTruthy();
  });

  it('a counts service starts empty, adds items and applies the multi-item discount', async () => {
    await setup('/service/sofa');
    expect(await screen.findByText('어떤 소파인가요?')).toBeTruthy();
    expect(screen.getByText('먼저 골라 주세요')).toBeTruthy();
    expect(screen.getByRole('button', { name: '상담 신청', disabled: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '1~2인용 +' }));
    expect(screen.getAllByText('79,000원')).toHaveLength(2); // the option line and the bottom bar
    await fireEvent.press(screen.getByRole('button', { name: '3인용 +' }));
    expect(screen.getByText('10% 할인 적용 (2개 이상 선택)')).toBeTruthy();
    expect(screen.getByText('160,200원')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '3인용 −' }));
    expect(screen.queryByText('10% 할인 적용 (2개 이상 선택)')).toBeNull();
  });

  it('a fixed-price service shows its price and time between thin lines, with no scope link (c07)', async () => {
    await setup('/service/move_in');
    expect(await screen.findByText('300,000원')).toBeTruthy();
    expect(screen.getByText('예상 금액')).toBeTruthy(); // consultation first, the default
    expect(screen.getByText('약 4시간')).toBeTruthy();
    expect(screen.getByText('상담 후 금액이 확정돼요. 부가세 포함.')).toBeTruthy();
    expect(screen.queryByRole('link', { name: /서비스 범위/ })).toBeNull();
    expect(screen.getByRole('button', { name: '상담 신청' })).toBeTruthy();
  });

  it('an unknown service code says there is nothing to show', async () => {
    await setup('/service/nope');
    expect(await screen.findByText('아직 등록된 내용이 없어요')).toBeTruthy();
  });
});

describe('home', () => {
  it('shows an error with retry when the server fails, not the built-in groups', async () => {
    await setup('/', { groups: 'error' });
    expect(await screen.findByText('문제가 생겼어요. 잠시 후 다시 시도해 주세요.')).toBeTruthy();
    expect(screen.getByRole('button', { name: '다시 시도' })).toBeTruthy();
  });
});

import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, screen } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';

import TabsLayout from '../app/(tabs)/_layout';
import Bookings from '../app/(tabs)/bookings';
import Chat from '../app/(tabs)/chat';
import Home from '../app/(tabs)/index';
import More from '../app/(tabs)/more';
import ServiceScreen from '../app/service/[code]';
import SignIn from '../app/sign-in';
import { apiBase, pick, pickServiceCode } from '../src/api';

initI18n('ko');

let otpCalls = 0;
const server = (call: FakeCall) => {
  switch (`${call.method} ${call.path}`) {
    case 'GET /v1/services':
      return { body: [{ code: 'kitchen', pricing: { type: 'fixed', price: 45000, minutes: 120 } }] };
    case 'GET /v1/service-groups':
      return { body: {} };
    case 'GET /v1/content':
      return call.query.includes('kind=notice')
        ? { body: [{ id: 'n1', kind: 'notice', title: { ko: '설 연휴 안내' }, created_at: '2026-01-20T00:00:00Z' }] }
        : { body: [] };
    case 'POST /v1/auth/otp':
      otpCalls += 1;
      return { body: { dev_code: otpCalls === 1 ? '111111' : '222222' } };
    default:
      return undefined;
  }
};

async function setup(initialUrl = '/') {
  const { api, calls } = fakeApi(server);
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
      '(tabs)/_layout': TabsLayout,
      '(tabs)/index': Home,
      '(tabs)/bookings': Bookings,
      '(tabs)/chat': Chat,
      '(tabs)/more': More,
      'service/[code]': ServiceScreen,
      'sign-in': SignIn,
    },
    { initialUrl },
  );
  return { api, calls };
}

describe('tabs and home', () => {
  it('shows the latest notice and swaps to 내 쿠폰함 in place, which asks a guest to sign in', async () => {
    await setup();
    expect(await screen.findByText('설 연휴 안내')).toBeTruthy();
    expect(screen.getByText('공지')).toBeTruthy();
    await fireEvent.press(screen.getByRole('tab', { name: '내 쿠폰함' }));
    expect(await screen.findByText('로그인하면 받은 쿠폰을 볼 수 있어요')).toBeTruthy();
    expect(screen.queryByText('설 연휴 안내')).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '로그인' }));
    expect(await screen.findByLabelText('휴대폰 번호를 알려 주세요')).toBeTruthy();
  });

  it('opens 내 예약 from the tab bar', async () => {
    await setup();
    await fireEvent.press(await screen.findByRole('button', { name: /내 예약/ }));
    expect(await screen.findByText('예약은 이렇게 진행돼요')).toBeTruthy();
  });
});

describe('sign-in code step', () => {
  it('resends after the countdown and goes back to the number', async () => {
    jest.useFakeTimers();
    otpCalls = 0;
    await setup('/sign-in');
    await fireEvent.changeText(await screen.findByLabelText('휴대폰 번호를 알려 주세요'), '01012345678');
    await fireEvent.press(screen.getByRole('checkbox', { name: /^이용약관 동의, 필수/ }));
    await fireEvent.press(screen.getByRole('checkbox', { name: /^개인정보 수집·이용 동의, 필수/ }));
    await fireEvent.press(screen.getByRole('button', { name: '인증번호 받기' }));
    expect(await screen.findByDisplayValue('111111')).toBeTruthy();
    expect(screen.getByRole('button', { name: '다시 받기 (60)', disabled: true })).toBeTruthy();
    for (let i = 0; i < 60; i += 1) await act(() => jest.advanceTimersByTime(1000));
    await fireEvent.press(screen.getByRole('button', { name: '다시 받기' }));
    expect(await screen.findByDisplayValue('222222')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '뒤로' }));
    expect(await screen.findByLabelText('휴대폰 번호를 알려 주세요')).toBeTruthy();
    jest.useRealTimers();
  });
});

describe('api helpers', () => {
  const env = process.env.EXPO_PUBLIC_API_BASE;
  afterEach(() => {
    process.env.EXPO_PUBLIC_API_BASE = env;
  });

  it('reads the API origin from the build environment without a trailing slash', () => {
    process.env.EXPO_PUBLIC_API_BASE = 'https://uzipsa.co.kr/';
    expect(apiBase()).toBe('https://uzipsa.co.kr');
    delete process.env.EXPO_PUBLIC_API_BASE;
    expect(() => apiBase()).toThrow('EXPO_PUBLIC_API_BASE is not set');
  });

  it('picks the language of stored content and finds console picks', () => {
    expect(pick({ ko: '안녕', en: 'Hi' }, 'en')).toBe('Hi');
    expect(pick({ ko: '안녕' }, 'en')).toBe('안녕');
    expect(pick('plain', 'ko')).toBe('plain');
    expect(pick(42, 'ko')).toBe('');
    expect(pick({ ko: 1 }, 'ko')).toBe('');
    expect(pickServiceCode({ id: 'b', kind: 'banner', title: 't', body: { link: 'service/sofa' } })).toBe('sofa');
    expect(pickServiceCode({ id: 'b', kind: 'banner', title: 't', link: 'https://x' })).toBeNull();
  });
});

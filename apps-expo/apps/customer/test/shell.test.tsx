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
import Reviews from '../app/reviews';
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
    case 'GET /v1/public/proof':
      return {
        body: {
          homes_this_month: 32,
          rating: 3.9,
          review_count: 67,
          reviews: [
            {
              booking_id: 'r1',
              rating: 5,
              body: '후드까지 꼼꼼하게 닦아 주셨어요.',
              name: '윤*윤',
              service_code: 'kitchen',
            },
          ],
        },
      };
    case 'GET /v1/public/reviews':
      return call.query.includes('cursor=p2')
        ? {
            body: [
              {
                booking_id: 'r3',
                rating: 3,
                body: '마무리는 깔끔했어요.',
                name: '정*우',
                service_code: 'studio',
                created_at: '2026-11-18T03:00:00Z',
              },
            ],
          }
        : {
            headers: { 'X-Next-Cursor': 'p2' },
            body: [
              {
                booking_id: 'r1',
                rating: 5,
                body: '후드까지 꼼꼼하게 닦아 주셨어요.',
                name: '윤*윤',
                service_code: 'kitchen',
                created_at: '2026-11-28T03:00:00Z',
              },
              {
                booking_id: 'r2',
                rating: 4,
                body: '줄눈이 밝아졌어요.',
                name: '김*희',
                service_code: 'bathroom',
                created_at: '2026-11-26T03:00:00Z',
              },
            ],
          };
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
      reviews: Reviews,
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
    // Design c04: the code's time left, 다시 받기 opening after the server's one-minute cooldown.
    expect(screen.getByText('남은 시간 3:00')).toBeTruthy();
    expect(screen.getByRole('button', { name: '다시 받기', disabled: true })).toBeTruthy();
    for (let i = 0; i < 60; i += 1) await act(() => jest.advanceTimersByTime(1000));
    expect(screen.getByText('남은 시간 2:00')).toBeTruthy();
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

  it('shows the recent reviews, the numbers and the three promises at the bottom of home (c26)', async () => {
    await setup();
    expect(await screen.findByText('후드까지 꼼꼼하게 닦아 주셨어요.')).toBeTruthy();
    expect(screen.getByText('★ 5 · 윤*윤 · 주방 청소')).toBeTruthy();
    expect(screen.getByText('평균 평점 3.9점 · 후기 67개')).toBeTruthy();
    expect(screen.getByText('이번 달 32집을 청소했어요')).toBeTruthy();
    expect(screen.getByText('방문 2일 전까지 무료로 취소할 수 있어요')).toBeTruthy();
    await fireEvent.press(screen.getByRole('link', { name: '후기 전체 보기 ›' }));
    expect(await screen.findByText('★ 4 · 김*희 · 화장실 청소 · 11월 26일')).toBeTruthy();
  });

  it('후기 전체 filters by service and loads the next page (c26a)', async () => {
    const { calls } = await setup('/reviews');
    expect(await screen.findByText('3.9')).toBeTruthy();
    expect(screen.getByText('후기 67개')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '화장실' }));
    expect(screen.queryByText('후드까지 꼼꼼하게 닦아 주셨어요.')).toBeNull();
    expect(screen.getByText('줄눈이 밝아졌어요.')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '전체' }));
    await act(async () => {
      fireEvent(screen.getByTestId('reviews'), 'endReached');
    });
    expect(await screen.findByText('마무리는 깔끔했어요.')).toBeTruthy();
    expect(calls.some((c) => c.path === '/v1/public/reviews' && c.query.includes('cursor=p2'))).toBe(true);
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

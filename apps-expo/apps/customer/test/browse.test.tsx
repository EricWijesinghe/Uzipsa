import { describe, expect, it } from '@jest/globals';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';

import { ApiProvider } from '@uzipsa/api';
import { fakeApi, type FakeCall } from '@uzipsa/api/src/testing';
import { initI18n } from '@uzipsa/i18n';

import GroupScreen from '../app/group/[code]';
import ServiceScreen from '../app/service/[code]';
import SignIn from '../app/sign-in';
import Home from '../app/(tabs)/index';

initI18n('ko');

const catalogue = (call: FakeCall) => {
  switch (`${call.method} ${call.path}`) {
    case 'GET /v1/service-groups':
      return {
        body: {
          groups: [
            {
              code: 'living',
              title: { ko: '거주 청소' },
              chooser: 'list',
              icon: 'svc_living',
              badge: 'HOT',
              services: ['kitchen', 'bathroom', 'window'],
            },
          ],
        },
      };
    case 'GET /v1/services':
      return {
        body: [
          { code: 'kitchen', pricing: { type: 'fixed', price: 45000, minutes: 120 } },
          { code: 'bathroom', pricing: { type: 'fixed', price: 59000, minutes: 90 } },
          { code: 'window', pricing: { type: 'quote' } },
        ],
      };
    case 'GET /v1/content':
      return call.query.includes('kind=banner')
        ? {
            body: [
              {
                id: 'b1',
                kind: 'banner',
                link: 'service/kitchen',
                title: { ko: '주방만 깔끔하게' },
                body: { text: { ko: '싱크대와 가스레인지까지' } },
              },
              { id: 'b2', kind: 'banner', title: { ko: '파트너 모집 중' } },
            ],
          }
        : { body: [] };
    case 'POST /v1/auth/otp':
      return { body: { dev_code: '712409' } };
    case 'POST /v1/auth/verify':
      return {
        body: { access_token: 'a', refresh_token: 'r', role: 'customer', subject: 's', is_new: false },
      };
    default:
      return undefined;
  }
};

async function setup(initialUrl: string) {
  const { api, calls } = fakeApi(catalogue);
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
      'group/[code]': GroupScreen,
      'service/[code]': ServiceScreen,
      'sign-in': SignIn,
    },
    { initialUrl },
  );
  return { api, calls };
}

describe('browse', () => {
  it('shows a console pick under 추천 서비스 and keeps it out of the banners', async () => {
    await setup('/');
    expect(await screen.findByText('추천 서비스')).toBeTruthy();
    expect(await screen.findByText('주방만 깔끔하게')).toBeTruthy();
    expect(screen.getByText('파트너 모집 중')).toBeTruthy();
    expect(screen.getByText('1/1')).toBeTruthy();
    await fireEvent.press(screen.getByText('싱크대와 가스레인지까지'));
    expect(await screen.findByText('예약하기')).toBeTruthy();
  });

  it('goes from a home group to the service detail with its final price', async () => {
    await setup('/');
    expect(await screen.findByText('HOT')).toBeTruthy();
    await fireEvent.press(screen.getByText('거주 청소'));
    expect(await screen.findByText('화장실 청소')).toBeTruthy();
    expect(screen.queryByText('창문 청소')).toBeNull(); // quote services stay out of the catalogue
    await fireEvent.press(await screen.findByText('주방 청소'));
    expect((await screen.findAllByText('45,000원')).length).toBe(2); // fact card and bottom bar (c07)
    expect(screen.getByText('2시간')).toBeTruthy();
    expect(screen.getByText('금액 (VAT 포함)')).toBeTruthy();
    expect(screen.getByText('결제 후 추가 금액이 발생하지 않습니다.')).toBeTruthy();
    expect(screen.queryByText('예상 금액')).toBeNull();
    expect(screen.getByText('예약하기')).toBeTruthy();
  });

  it('asks a guest to sign in before booking, then signs in with the phone code', async () => {
    const { api, calls } = await setup('/service/kitchen');
    await fireEvent.press(await screen.findByText('예약하기'));
    expect(await screen.findByText('예약을 확정하려면 로그인하세요')).toBeTruthy();

    await fireEvent.changeText(screen.getByLabelText('휴대폰 번호를 알려주세요'), '01012345678');
    expect(screen.getByDisplayValue('010-1234-5678')).toBeTruthy();
    expect(screen.getByRole('button', { name: '인증번호 받기', disabled: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('checkbox', { name: '이용약관 동의, 필수' }));
    await fireEvent.press(screen.getByRole('checkbox', { name: '개인정보 수집·이용 동의, 필수' }));
    await fireEvent.press(screen.getByRole('button', { name: '인증번호 받기' }));

    // the development server returns the code, which fills in
    expect(await screen.findByDisplayValue('712409')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '확인' }));
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(true));

    const verify = calls.find((c) => c.path === '/v1/auth/verify');
    expect(verify?.body).toMatchObject({ phone: '01012345678', code: '712409', audience: 'customer' });
    expect(calls.find((c) => c.path === '/v1/auth/otp')?.body).toMatchObject({ phone: '01012345678' });
  });
});

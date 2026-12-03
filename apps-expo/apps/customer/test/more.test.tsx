import { describe, expect, it } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Text } from 'react-native';

import { memoryKeyStore } from '@uzipsa/api';

import More from '../app/(tabs)/more';
import Home from '../app/(tabs)/index';
import AddressPick from '../app/book/address';
import ContentList from '../app/content/[kind]';
import Account from '../app/more/account';
import AddressForm from '../app/more/address-form';
import Addresses from '../app/more/addresses';
import BusinessInfo from '../app/more/business';
import Consents from '../app/more/consents';
import Coupons from '../app/more/coupons';
import Export from '../app/more/export';
import Payments from '../app/more/payments';
import Notifications from '../app/notifications';
import SignIn from '../app/sign-in';
import { getDraft, setDraft } from '../src/draft';
import { LANG_KEY, setLangStore } from '../src/lang';
import { savePushToken } from '../src/push-token';
import { callsTo, json, setup, type Server } from './harness';

const ADDRESS = {
  id: 'a1',
  kind: 'home',
  label: '우리집',
  road_address: '서울 마포구 월드컵북로 400',
  detail: '101호',
  district_code: '11440',
  size_pyeong: 8,
};

const ROUTES = {
  index: Home,
  more: More,
  scope: () => <Text>SCOPE</Text>,
  'more/account': Account,
  'more/consents': Consents,
  'more/export': Export,
  'more/addresses': Addresses,
  'more/address-form': AddressForm,
  'more/coupons': Coupons,
  'more/payments': Payments,
  'more/business': BusinessInfo,
  'content/[kind]': ContentList,
  'book/address': AddressPick,
  notifications: Notifications,
  'sign-in': SignIn,
};

function server(opts: { search?: boolean } = {}) {
  const route: Server = (call) => {
    switch (`${call.method} ${call.path}`) {
      case 'GET /v1/me':
        return { body: { name: '김고객', phone: '01012345678', created_at: '2026-01-02T00:00:00Z' } };
      case 'PATCH /v1/me':
      case 'DELETE /v1/me':
        return { body: {} };
      case 'GET /v1/me/coupons':
        return {
          body: [
            { id: 'c1', name: 'welcome_any', amount: 5000, expires_at: '2099-01-01T00:00:00Z' },
            {
              id: 'c2',
              name: '여름 쿠폰',
              amount: 3000,
              service_code: 'kitchen',
              expires_at: '2099-01-01T00:00:00Z',
              used_booking_id: 'b1',
            },
          ],
        };
      case 'GET /v1/me/consents':
        return {
          body: {
            items: [
              { kind: 'terms', granted: true },
              { kind: 'privacy', granted: true },
              { kind: 'marketing', granted: false },
            ],
            version: '2026-11-17',
            reconsent_required: false,
          },
        };
      case 'PUT /v1/me/consents':
        return { body: {} };
      case 'GET /v1/me/export':
        return { body: { name: '김고객', bookings: [] } };
      case 'GET /v1/me/addresses':
        return { body: [ADDRESS] };
      case 'POST /v1/me/addresses':
        return { body: { ...ADDRESS, id: 'a9', ...json(call) } };
      case 'PUT /v1/me/addresses/a1':
      case 'DELETE /v1/me/addresses/a1':
        return { body: {} };
      case 'GET /v1/features':
        return { body: { address_search: opts.search ?? true } };
      case 'GET /v1/address/search':
        return {
          body: {
            results: [
              { road_address: '서울특별시 마포구 월드컵북로 400', jibun_address: '상암동 1', district_code: '11440' },
            ],
          },
        };
      case 'GET /v1/checkouts':
        return {
          body: [
            {
              id: 'k1',
              order_name: '주방 청소',
              amount: 45000,
              method: 'card',
              status: 'paid',
              created_at: '2026-11-20',
            },
          ],
          headers: { 'X-Next-Cursor': 'p2' },
        };
      case 'GET /v1/brand':
        return {
          body: {
            support_phone: '1588-0000',
            support_hours: '평일 9-18시',
            company: { legal_name: '주식회사 도다', ceo: '홍길동', registration_no: '123-45-67890' },
          },
        };
      case 'GET /v1/content':
        return call.query.includes('kind=faq')
          ? {
              body: [
                {
                  id: 'f1',
                  kind: 'faq',
                  title: { ko: '취소는 언제까지?' },
                  body: { text: { ko: '방문 2일 전까지 무료예요' } },
                },
              ],
            }
          : { body: [] };
      case 'GET /v1/me/notifications':
        return {
          body: [
            {
              id: 'n1',
              title: '결제 요청이 도착했어요',
              body: '48시간 안에 결제해 주세요',
              created_at: '2026-11-25T00:00:00Z',
            },
          ],
        };
      case 'POST /v1/me/notifications/read':
        return { body: {} };
      case 'GET /v1/services':
        return { body: [] };
      case 'GET /v1/service-groups':
        return { body: {} };
      default:
        return undefined;
    }
  };
  return route;
}

describe('더보기', () => {
  it('shows the member line, the coupon count, and the light-only theme', async () => {
    await setup(ROUTES, server(), '/more');
    expect(await screen.findByText('김고객님')).toBeTruthy();
    expect(await screen.findByText('1장')).toBeTruthy();
    expect(screen.queryByText('포인트')).toBeNull();
    await fireEvent.press(screen.getByText('테마'));
    expect(await screen.findByText('지금은 라이트 테마만 쓸 수 있어요.')).toBeTruthy();
  });

  it('switches every screen to English from the 언어 row and keeps the choice on the phone', async () => {
    const lang = memoryKeyStore();
    await setup(ROUTES, server(), '/more');
    setLangStore(lang);
    await fireEvent.press(await screen.findByText('언어'));
    await fireEvent.press(await screen.findByText('English'));
    expect(await screen.findByText('Language')).toBeTruthy();
    expect(screen.getByText('More')).toBeTruthy();
    await waitFor(() => expect(lang.data.get(LANG_KEY)).toBe('en'));
    await fireEvent.press(screen.getByText('Language'));
    await fireEvent.press(await screen.findByText('한국어'));
    expect(await screen.findByText('언어')).toBeTruthy();
    await waitFor(() => expect(lang.data.get(LANG_KEY)).toBe('ko'));
  });

  it('offers a guest the phone sign-in', async () => {
    await setup(ROUTES, server(), '/more', { signedIn: false });
    await fireEvent.press(await screen.findByRole('button', { name: '휴대폰 번호로 시작하기' }));
    expect(await screen.findByLabelText('휴대폰 번호를 알려 주세요')).toBeTruthy();
  });

  it('lists usable coupons first, then used ones', async () => {
    await setup(ROUTES, server(), '/more');
    await fireEvent.press(await screen.findByText('쿠폰'));
    expect(await screen.findByText('5,000원 · 가입 축하 쿠폰')).toBeTruthy();
    expect(screen.getByText('주방 청소 · 사용 완료')).toBeTruthy();
    expect(screen.getByText('사용 가능한 쿠폰')).toBeTruthy();
  });

  it('shows payment history with 결제 wording and loads more', async () => {
    const { calls } = await setup(ROUTES, server(), '/more/payments');
    expect(await screen.findByText('주방 청소')).toBeTruthy();
    expect(screen.getByText('신용·체크카드 · 2026.11.20 · 결제 완료')).toBeTruthy();
    expect(screen.getByText('45,000원')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '더 보기' }));
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/checkouts')[1]?.query).toContain('cursor=p2'));
  });

  it('shows the seller details from the brand', async () => {
    await setup(ROUTES, server(), '/more/business');
    expect(await screen.findByText('주식회사 도다')).toBeTruthy();
    expect(screen.getByText('123-45-67890')).toBeTruthy();
    expect(screen.getByText('1588-0000')).toBeTruthy();
  });

  it('opens a FAQ answer', async () => {
    await setup(ROUTES, server(), '/content/faq');
    await fireEvent.press(await screen.findByText('취소는 언제까지?'));
    expect(screen.getByText('방문 2일 전까지 무료예요')).toBeTruthy();
  });

  it('lists alerts and marks them read', async () => {
    const { calls } = await setup(ROUTES, server(), '/notifications');
    expect(await screen.findByText('결제 요청이 도착했어요')).toBeTruthy();
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/me/notifications/read')).toHaveLength(1));
  });

  it('the home bell opens the alerts', async () => {
    await setup(ROUTES, server(), '/');
    await fireEvent.press(await screen.findByRole('button', { name: '알림' }));
    expect(await screen.findByText('결제 요청이 도착했어요')).toBeTruthy();
  });
});

describe('account', () => {
  it('saves the name, shows the export, and deletes the account after asking', async () => {
    const base = server();
    const { api, calls, pending } = await setup(
      ROUTES,
      (c) => (c.path === '/v1/me/push-token' ? { body: {} } : base(c)),
      '/more/account',
      { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } },
    );
    await savePushToken(api, 'fcm-1');
    expect(await screen.findByText('010-1234-5678')).toBeTruthy();
    expect(screen.getByText('2026.01.02 가입')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('이름'), '김우집');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(callsTo(calls, 'PATCH', '/v1/me')[0]?.body).toEqual({ name: '김우집' }));

    await fireEvent.press(screen.getByText('회원 탈퇴'));
    expect(await screen.findByText(/되돌릴 수 없어요/)).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: '회원 탈퇴' }).at(-1)!);
    await waitFor(() => expect(callsTo(calls, 'DELETE', '/v1/me')).toHaveLength(1));
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(false));
    // The phone stops getting this member's pushes, and no payment of theirs is resumed here.
    const order = calls.filter((c) => c.method === 'DELETE').map((c) => c.path);
    expect(order).toEqual(['/v1/me/push-token', '/v1/me']);
    expect(callsTo(calls, 'DELETE', '/v1/me/push-token')[0]?.body).toEqual({ token: 'fcm-1' });
    expect(pending.data.size).toBe(0);
  });

  it('shows the data export as text', async () => {
    await setup(ROUTES, server(), '/more/export');
    expect(await screen.findByText(/"name": "김고객"/)).toBeTruthy();
    expect(screen.getByRole('button', { name: '공유하기' })).toBeTruthy();
  });

  it('keeps required consents on and saves the optional ones', async () => {
    const { calls } = await setup(ROUTES, server(), '/more/consents');
    await fireEvent.press(await screen.findByRole('checkbox', { name: /^이용약관 동의, 필수/ }));
    expect(screen.getByRole('checkbox', { name: /^이용약관 동의, 필수/ }).props.accessibilityState).toMatchObject({
      checked: true,
    });
    expect(screen.getByRole('button', { name: '저장', disabled: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('checkbox', { name: '마케팅 정보 수신 동의, 선택' }));
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(callsTo(calls, 'PUT', '/v1/me/consents')).toHaveLength(1));
    expect(callsTo(calls, 'PUT', '/v1/me/consents')[0]?.body).toEqual({
      consents: [
        { kind: 'terms', granted: true, version: '2026-11-17' },
        { kind: 'privacy', granted: true, version: '2026-11-17' },
        { kind: 'overseas_transfer', granted: false, version: '2026-11-17' },
        { kind: 'marketing', granted: true, version: '2026-11-17' },
      ],
    });
  });
});

describe('addresses', () => {
  it('lists, edits and deletes saved addresses', async () => {
    const { calls } = await setup(ROUTES, server(), '/more/addresses');
    expect(await screen.findByText('우리집 · 8평')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '삭제' }));
    await fireEvent.press(screen.getAllByRole('button', { name: '삭제' }).at(-1)!);
    await waitFor(() => expect(callsTo(calls, 'DELETE', '/v1/me/addresses/a1')).toHaveLength(1));

    await fireEvent.press(screen.getByText('우리집 · 8평'));
    expect(await screen.findByDisplayValue('101호')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('집 크기 (평)'), '9평');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() =>
      expect(callsTo(calls, 'PUT', '/v1/me/addresses/a1')[0]?.body).toMatchObject({ size_pyeong: 9 }),
    );
  });

  it('adds an address found by search and picks it for the request', async () => {
    setDraft(null);
    const { calls } = await setup(ROUTES, server(), '/more/address-form?pick=1');
    setDraft({ service: 'kitchen', quote: false, needsPrep: false, unitIndex: null, estimate: 45000 });
    await fireEvent.changeText(await screen.findByLabelText('도로명, 건물명, 지번으로 검색'), '월');
    await fireEvent.press(screen.getByRole('button', { name: '검색' }));
    expect(await screen.findByText('두 글자 이상 입력해 주세요')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('도로명, 건물명, 지번으로 검색'), '월드컵북로');
    await fireEvent.press(screen.getByRole('button', { name: '검색' }));
    await fireEvent.press(await screen.findByText('서울특별시 마포구 월드컵북로 400'));
    // The result list collapses; the picked address stays shown on its own.
    expect(screen.queryByRole('button', { name: /월드컵북로 400/ })).toBeNull();
    expect(screen.getByText('서울특별시 마포구 월드컵북로 400')).toBeTruthy();
    expect(screen.getByRole('button', { name: '마포구', selected: true })).toBeTruthy();
    expect(screen.getByRole('button', { name: '저장', disabled: true })).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('상세주소'), '202호');
    await fireEvent.changeText(screen.getByLabelText('집 크기 (평)'), '24');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/me/addresses')).toHaveLength(1));
    expect(callsTo(calls, 'POST', '/v1/me/addresses')[0]?.body).toEqual({
      kind: 'home',
      label: '집',
      road_address: '서울특별시 마포구 월드컵북로 400',
      detail: '202호',
      district_code: '11440',
      size_pyeong: 24,
    });
    await waitFor(() => expect(getDraft()?.addressId).toBe('a9'));
  });

  it('takes a typed address when the server has no address search', async () => {
    await setup(ROUTES, server({ search: false }), '/more/address-form');
    expect(await screen.findByText(/주소를 직접 입력해 주세요/)).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('도로명 주소'), '서울 강남구 테헤란로 1');
    await fireEvent.changeText(screen.getByLabelText('상세주소'), '3층');
    await fireEvent.press(screen.getByRole('button', { name: '강남구' }));
    await fireEvent.changeText(screen.getByLabelText('집 크기 (평)'), '30');
    expect(screen.getByRole('button', { name: '저장' }).props.accessibilityState).toMatchObject({ disabled: false });
  });
});

import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Share, Text } from 'react-native';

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
import PaymentDetail from '../app/more/payment';
import Payments from '../app/more/payments';
import Withdraw from '../app/more/withdraw';
import LegalText from '../app/legal/[slug]';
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
  'more/payment': PaymentDetail,
  'more/withdraw': Withdraw,
  'legal/[slug]': LegalText,
  'booking/[id]': () => <Text>BOOKING</Text>,
  'more/business': BusinessInfo,
  'content/[kind]': ContentList,
  'book/address': AddressPick,
  notifications: Notifications,
  'sign-in': SignIn,
};

const BOOKING = {
  id: 'b1',
  number: 'B-1001',
  service_code: 'kitchen',
  status: 1,
  visit_date: '2026-11-27',
  start_hour: 9,
  final_price: 50000,
  discount: 5000,
  created_at: '2026-11-20T00:00:00Z',
};

function server(
  opts: { search?: boolean; cancelled?: boolean; addresses?: number; hits?: Record<string, unknown>[] } = {},
) {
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
        return {
          body: {
            name: '김고객',
            bookings: [],
            payments: [{ booking: 'B-1001', kind: 'full', amount: 45000, refunded_amount: 40500 }],
          },
        };
      case 'GET /v1/bookings/b1':
        return {
          body: opts.cancelled ? { ...BOOKING, status: -1, cancelled_at: '2026-11-21T06:05:00Z' } : BOOKING,
        };
      case 'GET /v1/me/addresses':
        return {
          body: (opts.addresses ?? 1) > 1 ? [ADDRESS, { ...ADDRESS, id: 'a2', label: '회사' }] : [ADDRESS],
        };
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
            results: opts.hits ?? [
              { road_address: '서울특별시 마포구 월드컵북로 400', jibun_address: '상암동 1', district_code: '11440' },
            ],
          },
        };
      case 'GET /v1/checkouts':
        return {
          body: [
            {
              id: 'k1',
              kind: 'deposit',
              booking_id: 'b1',
              amount: 45000,
              method: 'card',
              status: 'paid',
              created_at: '2026-11-20T09:14:00Z',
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
        if (call.query.includes('kind=faq')) {
          return {
            body: [
              {
                id: 'f1',
                kind: 'faq',
                title: { ko: '취소는 언제까지?' },
                body: { text: { ko: '방문 2일 전까지 무료예요' } },
              },
            ],
          };
        }
        if (call.query.includes('kind=notice')) {
          return {
            body: [
              {
                id: 'n1',
                kind: 'notice',
                title: { ko: '연말 예약 마감 안내' },
                body: { text: { ko: '12월 18일까지 상담 신청해 주세요.' } },
                created_at: '2026-12-01T01:00:00Z',
              },
            ],
          };
        }
        if (call.query.includes('kind=tip')) {
          return {
            body: [
              {
                id: 't1',
                kind: 'tip',
                title: { ko: '후드 기름때, 이렇게 미리 불려 두세요' },
                body: { text: { ko: '베이킹소다를 푼 뜨거운 물에 담가 두세요.' } },
                created_at: '2026-11-25T01:00:00Z',
              },
            ],
          };
        }
        if (call.query.includes('kind=legal')) {
          return {
            body: [
              {
                id: 'l1',
                kind: 'legal',
                slug: 'terms',
                title: { ko: '이용약관' },
                body: { text: { ko: '제1조 (목적)\n이 약관은 이용 조건을 정해요.\n\n부칙' } },
                created_at: '2026-11-30T15:00:00Z',
              },
            ],
          };
        }
        return { body: [] };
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
  it('shows the name, phone and coupon count, without the theme menu (m01)', async () => {
    await setup(ROUTES, server(), '/more');
    expect(await screen.findByText('김고객님')).toBeTruthy();
    expect(await screen.findByText('010-1234-5678')).toBeTruthy();
    expect(await screen.findByText('1장')).toBeTruthy();
    expect(screen.queryByText('포인트')).toBeNull();
    expect(screen.queryByText('테마')).toBeNull();
    expect(screen.queryByText('청소 팁')).toBeNull();
  });

  it('공지사항 opens 우집사 소식 with notices and tips, split by chips (m08a)', async () => {
    await setup(ROUTES, server(), '/more');
    await fireEvent.press(await screen.findByText('공지사항'));
    expect(await screen.findByText('우집사 소식')).toBeTruthy();
    expect(await screen.findByText('후드 기름때, 이렇게 미리 불려 두세요')).toBeTruthy();
    expect(screen.getByText('공지 · 12월 1일')).toBeTruthy();
    await fireEvent.press(screen.getByText('연말 예약 마감 안내'));
    expect(screen.getByText('12월 18일까지 상담 신청해 주세요.')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '공지' }));
    expect(screen.queryByText('후드 기름때, 이렇게 미리 불려 두세요')).toBeNull();
    expect(screen.getByText('연말 예약 마감 안내')).toBeTruthy();
  });

  it('약관·개인정보 처리방침 lists the documents and opens one in the app (m08b, m08c)', async () => {
    await setup(ROUTES, server(), '/more');
    await fireEvent.press(await screen.findByText('약관·개인정보 처리방침'));
    expect(await screen.findByText('마케팅 정보 수신 안내')).toBeTruthy();
    expect(screen.getByText('오픈소스 라이선스')).toBeTruthy();
    await fireEvent.press(screen.getByText('서비스 이용약관'));
    expect(await screen.findByText('시행일 2026년 12월 1일')).toBeTruthy();
    expect(screen.getByText('제1조 (목적)')).toBeTruthy();
    expect(screen.getByText('이 약관은 이용 조건을 정해요.')).toBeTruthy();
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
    expect(screen.getByText('신용·체크카드 · 11월 20일 · 결제')).toBeTruthy();
    expect(screen.getByText('45,000원')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '더 보기' }));
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/checkouts')[1]?.query).toContain('cursor=p2'));
  });

  it('a payment opens 결제 상세 with the money lines and the booking (m04a)', async () => {
    await setup(ROUTES, server(), '/more/payments');
    await fireEvent.press(await screen.findByText('주방 청소'));
    expect(await screen.findByText('결제 상세')).toBeTruthy();
    expect(screen.getByText('결제 완료')).toBeTruthy();
    expect(screen.getByText('50,000원')).toBeTruthy();
    expect(screen.getByText('−5,000원')).toBeTruthy();
    expect(screen.getByText('11월 20일 오후 6:14')).toBeTruthy();
    expect(screen.getByText('B-1001')).toBeTruthy();
    await fireEvent.press(screen.getByText('예약 상세 보기'));
    expect(await screen.findByText('BOOKING')).toBeTruthy();
  });

  it('a cancelled booking shows as 환불 and opens 환불 상세 (m04b)', async () => {
    await setup(ROUTES, server({ cancelled: true }), '/more/payments');
    expect(await screen.findByText('신용·체크카드 · 11월 20일 · 환불')).toBeTruthy();
    await fireEvent.press(screen.getByText('주방 청소'));
    expect(await screen.findByText('40,500원')).toBeTruthy();
    expect(screen.getByText('4,500원')).toBeTruthy();
    expect(screen.getByText('11월 21일 오후 3:05')).toBeTruthy();
    expect(screen.getByText(/3~5영업일/)).toBeTruthy();
    expect(screen.queryByText('예약 상세 보기')).toBeNull();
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
  it('saves the name and deletes the account after the check and the last question (m06b, m06c)', async () => {
    const base = server();
    const { api, calls, pending } = await setup(
      ROUTES,
      (c) => (c.path === '/v1/me/push-token' ? { body: {} } : base(c)),
      '/more/account',
      { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } },
    );
    await savePushToken(api, 'fcm-1');
    expect(await screen.findByText('010-1234-5678')).toBeTruthy();
    expect(screen.getByText('2026년 1월 2일 가입')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('이름'), '김우집');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(callsTo(calls, 'PATCH', '/v1/me')[0]?.body).toEqual({ name: '김우집' }));

    await fireEvent.press(screen.getByText('회원 탈퇴'));
    expect(await screen.findByText('탈퇴하기 전에 확인해 주세요')).toBeTruthy();
    expect(await screen.findByText('남은 쿠폰 1장이 사라지고 되살릴 수 없어요.')).toBeTruthy();
    expect(screen.getByRole('button', { name: '탈퇴하기', disabled: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('checkbox', { name: '위 내용을 모두 확인했어요' }));
    await fireEvent.press(screen.getByRole('button', { name: '탈퇴하기' }));
    expect(await screen.findByText('정말 탈퇴할까요?')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '탈퇴' }));
    await waitFor(() => expect(callsTo(calls, 'DELETE', '/v1/me')).toHaveLength(1));
    await waitFor(() => expect(api.session.snapshot().signedIn).toBe(false));
    // The phone stops getting this member's pushes, and no payment of theirs is resumed here.
    const order = calls.filter((c) => c.method === 'DELETE').map((c) => c.path);
    expect(order).toEqual(['/v1/me/push-token', '/v1/me']);
    expect(callsTo(calls, 'DELETE', '/v1/me/push-token')[0]?.body).toEqual({ token: 'fcm-1' });
    expect(pending.data.size).toBe(0);
  });

  it('requests the data export and goes back with a note (m06a)', async () => {
    const share = jest.spyOn(Share, 'share').mockResolvedValue({ action: 'sharedAction', activityType: undefined });
    await setup(ROUTES, server(), '/more/account');
    await fireEvent.press(await screen.findByText('내 데이터 내려받기'));
    expect(await screen.findByText('상담 대화와 남긴 후기')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '내려받기 요청' }));
    await waitFor(() => expect(share).toHaveBeenCalledWith({ message: expect.stringContaining('"name": "김고객"') }));
    expect(await screen.findByText('요청했어요. 준비되면 알림을 보내 드릴게요')).toBeTruthy();
    expect(await screen.findByText('2026년 1월 2일 가입')).toBeTruthy();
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
  it('lists, edits and deletes saved addresses after asking (m05, m05a)', async () => {
    const { calls } = await setup(ROUTES, server({ addresses: 2 }), '/more/addresses');
    expect(await screen.findByText('우리집')).toBeTruthy();
    expect(screen.getAllByText('서울 마포구 월드컵북로 400 101호 · 8평')).toHaveLength(2);
    await fireEvent.press(screen.getAllByRole('button', { name: '삭제' })[0]!);
    expect(await screen.findByText('이 주소를 지울까요?')).toBeTruthy();
    expect(screen.getByText(/이미 신청한 예약의 주소는 그대로 남아요/)).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: '삭제' }).at(-1)!);
    await waitFor(() => expect(callsTo(calls, 'DELETE', '/v1/me/addresses/a1')).toHaveLength(1));
    expect(await screen.findByText('주소를 지웠어요')).toBeTruthy();

    await fireEvent.press(screen.getByText('우리집'));
    expect(await screen.findByDisplayValue('101호')).toBeTruthy();
    expect(screen.getByText('주소 수정')).toBeTruthy();
    expect(screen.getByText(/진행 중인 예약의 주소는 바뀌지 않아요/)).toBeTruthy();
    expect(screen.queryByText('공급 면적 기준이에요. 모르면 대략 적어 주세요.')).toBeNull();
    await fireEvent.changeText(screen.getByLabelText('평수'), '9평');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() =>
      expect(callsTo(calls, 'PUT', '/v1/me/addresses/a1')[0]?.body).toMatchObject({ size_pyeong: 9 }),
    );
  });

  it('keeps the last address: it can be edited, not deleted', async () => {
    await setup(ROUTES, server(), '/more/addresses');
    expect(await screen.findByText('우리집')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '삭제' })).toBeNull();
  });

  it('adds an address found by search and picks it for the request', async () => {
    setDraft(null);
    const { calls } = await setup(ROUTES, server(), '/more/address-form?pick=1');
    setDraft({ service: 'kitchen', quote: false, needsPrep: false, unitIndex: null, estimate: 45000 });
    expect(await screen.findByText('주소 추가')).toBeTruthy();
    expect(screen.getByText('공급 면적 기준이에요. 모르면 대략 적어 주세요.')).toBeTruthy();
    expect(screen.queryByLabelText('도로명, 건물명, 지번으로 검색')).toBeNull();
    await fireEvent.press(await screen.findByRole('button', { name: '주소' }));
    await fireEvent.changeText(await screen.findByLabelText('도로명, 건물명, 지번으로 검색'), '월');
    await fireEvent.press(screen.getByRole('button', { name: '검색' }));
    expect(await screen.findByText('두 글자 이상 입력해 주세요')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('도로명, 건물명, 지번으로 검색'), '월드컵북로');
    await fireEvent.press(screen.getByRole('button', { name: '검색' }));
    await fireEvent.press(await screen.findByText('서울특별시 마포구 월드컵북로 400'));
    // The result list collapses; the picked address stays shown on its own.
    expect(screen.queryByRole('button', { name: /월드컵북로 400/ })).toBeNull();
    expect(screen.getByText('서울특별시 마포구 월드컵북로 400')).toBeTruthy();
    // The search gave the district, so no district chips.
    expect(screen.queryByRole('button', { name: '마포구' })).toBeNull();
    expect(screen.getByRole('button', { name: '저장', disabled: true })).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('상세 주소'), '202호');
    await fireEvent.changeText(screen.getByLabelText('평수'), '24');
    await fireEvent.press(screen.getByRole('button', { name: '회사' }));
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/me/addresses')).toHaveLength(1));
    expect(callsTo(calls, 'POST', '/v1/me/addresses')[0]?.body).toEqual({
      kind: 'office',
      label: '회사',
      road_address: '서울특별시 마포구 월드컵북로 400',
      detail: '202호',
      district_code: '11440',
      size_pyeong: 24,
    });
    await waitFor(() => expect(getDraft()?.addressId).toBe('a9'));
    expect(await screen.findByText('주소를 추가했어요')).toBeTruthy();
  });

  it('fills the district of an address outside Seoul from the search and notes an area not served yet', async () => {
    const hits = [
      {
        road_address: '전라남도 나주시 빛가람로 101',
        jibun_address: '빛가람동 1',
        district_code: '46170',
        in_service_area: false,
      },
    ];
    const { calls } = await setup(ROUTES, server({ hits }), '/more/address-form');
    await fireEvent.press(await screen.findByRole('button', { name: '주소' }));
    await fireEvent.changeText(await screen.findByLabelText('도로명, 건물명, 지번으로 검색'), '빛가람로 101');
    await fireEvent.press(screen.getByRole('button', { name: '검색' }));
    await fireEvent.press(await screen.findByText('전라남도 나주시 빛가람로 101'));
    expect(screen.getByText('아직 서비스 지역이 아니에요. 상담 요청은 그대로 남길 수 있어요.')).toBeTruthy();
    expect(screen.queryByText('지역(시·군·구)을 알 수 없어요. 주소 검색으로 골라 주세요.')).toBeNull();
    await fireEvent.changeText(screen.getByLabelText('상세 주소'), '101동 202호');
    await fireEvent.changeText(screen.getByLabelText('평수'), '32');
    // Outside the service regions still saves: the owner decides, the customer can ask for a consultation.
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/me/addresses')).toHaveLength(1));
    expect(callsTo(calls, 'POST', '/v1/me/addresses')[0]?.body).toMatchObject({
      road_address: '전라남도 나주시 빛가람로 101',
      district_code: '46170',
    });
  });

  it('takes a typed address when the server has no address search', async () => {
    await setup(ROUTES, server({ search: false }), '/more/address-form');
    expect(await screen.findByText(/주소를 직접 입력해 주세요/)).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('주소'), '서울 테헤란로 1');
    // No district in the words: a note asks for the search, no Seoul-only chips.
    expect(screen.getByText('지역(시·군·구)을 알 수 없어요. 주소 검색으로 골라 주세요.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '강남구' })).toBeNull();
    await fireEvent.changeText(screen.getByLabelText('주소'), '서울 강남구 테헤란로 1');
    expect(screen.queryByText('지역(시·군·구)을 알 수 없어요. 주소 검색으로 골라 주세요.')).toBeNull();
    await fireEvent.changeText(screen.getByLabelText('상세 주소'), '3층');
    await fireEvent.changeText(screen.getByLabelText('평수'), '30');
    expect(screen.getByRole('button', { name: '저장' }).props.accessibilityState).toMatchObject({ disabled: false });
  });
});

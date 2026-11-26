import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Linking, Text } from 'react-native';

import ChatTab from '../app/(tabs)/chat';
import BookingDetail from '../app/booking/[id]';
import ChatRoom from '../app/chat/[threadId]';
import PayPage from '../app/pay/[checkoutId]';
import PayConfirm from '../app/pay/confirm';
import RequestStatus from '../app/request/[id]';
import { booking, callsTo, json, setup, type Server } from './harness';

type WebProps = { source: { uri: string }; onShouldStartLoadWithRequest: (r: { url: string }) => boolean };
const mockWeb: { props: WebProps | null } = { props: null };
jest.mock('react-native-webview', () => ({
  WebView: (props: WebProps) => {
    mockWeb.props = props;
    return null;
  },
}));
jest.mock('expo-image-picker', () => ({
  launchImageLibraryAsync: async () => ({
    canceled: false,
    assets: [{ uri: 'file:///p.jpg', fileName: 'p.jpg', mimeType: 'image/jpeg' }],
  }),
}));

const NOW = new Date().toISOString();
const HOUR_AGO = new Date(Date.now() - 3_600_000).toISOString();
const QUOTE_BODY = {
  booking_id: 'b1',
  final_price: 50000,
  deposit: 50000,
  service_code: 'kitchen',
  visit_date: '2030-01-11',
  start_hour: 10,
  note: '주차는 지하 2층',
};
const msg = (id: string, kind: string, body: unknown, created_at = HOUR_AGO, sender = 'staff') => ({
  id,
  thread_id: 't1',
  sender,
  kind,
  body,
  created_at,
});
const REQUESTED = booking({ final_price: 50000, deposit: 50000 });
const INTENT = {
  id: 'ck1',
  amount: 45000,
  total: 45000,
  points: 0,
  order_name: '주방 청소',
  method: 'card',
  gateway: 'tosspayments',
  channel_key: 'test_ck_x',
  cash_receipts: false,
};

const ROUTES = {
  index: () => <Text>HOME</Text>,
  '(tabs)/chat': ChatTab,
  'chat/[threadId]': ChatRoom,
  'pay/[checkoutId]': PayPage,
  'pay/confirm': PayConfirm,
  'booking/[id]': BookingDetail,
  'request/[id]': RequestStatus,
};

function server(
  opts: {
    messages?: unknown[];
    coupons?: unknown[];
    methods?: string[];
    confirm?: () => { status?: number; body: unknown };
  } = {},
) {
  const sent: unknown[] = [];
  const route: Server = (call) => {
    switch (`${call.method} ${call.path}`) {
      case 'GET /v1/chat/threads':
        return {
          body: [
            {
              id: 't1',
              topic: 'kitchen',
              booking_id: 'b1',
              unread_member: 2,
              last_message_at: NOW,
              last_message: { kind: 'quote', body: {} },
            },
            { id: 't2', topic: 'other', unread_member: 0, last_message_at: NOW, last_message: null },
          ],
        };
      case 'POST /v1/chat/threads':
        return { body: { id: 't2', topic: 'other', last_message_at: NOW } };
      case 'GET /v1/chat/threads/t1/messages':
        return {
          body: [
            msg('m1', 'system', { code: 'consultation_received', params: {} }),
            msg('m2', 'quote', QUOTE_BODY),
            ...(opts.messages ?? []),
            ...sent,
          ],
        };
      case 'GET /v1/chat/threads/t2/messages':
        return { body: [] };
      case 'POST /v1/chat/threads/t1/messages': {
        const m = msg(`s${sent.length}`, json(call).kind as string, json(call), NOW, 'customer');
        sent.push(m);
        return { body: m };
      }
      case 'POST /v1/chat/threads/t1/read':
      case 'POST /v1/chat/threads/t2/read':
        return { body: {} };
      case 'POST /v1/uploads':
        return { body: { url: 'https://cdn.test/p.jpg' } };
      case 'GET /v1/bookings/b1':
        return { body: REQUESTED };
      case 'GET /v1/me/coupons':
        return {
          body: opts.coupons ?? [
            { id: 'c1', name: 'coupon_welcome_any', amount: 5000, expires_at: '2099-01-01T00:00:00Z' },
            { id: 'c2', name: '여름 쿠폰', amount: 3000, expires_at: '2000-01-01T00:00:00Z' },
          ],
        };
      case 'POST /v1/bookings/b1/coupon': {
        const coupon = json(call).coupon_id;
        const discount = coupon === 'c1' ? 5000 : coupon === 'all' ? 50000 : 0;
        return { body: { ...REQUESTED, coupon_id: coupon, discount, deposit: 50000 - discount } };
      }
      case 'GET /v1/payments/methods':
        return {
          body: (opts.methods ?? ['card', 'transfer']).map((code) => ({
            code,
            flow: 'checkout',
            gateway: 'tosspayments',
          })),
        };
      case 'POST /v1/checkouts':
        return { body: INTENT };
      case 'POST /v1/checkouts/ck1/confirm':
        return opts.confirm?.() ?? { body: { status: 'paid', booking_id: 'b1' } };
      default:
        return undefined;
    }
  };
  return route;
}

const lastButton = (name: string) => screen.getAllByRole('button', { name }).at(-1)!;

afterEach(() => {
  mockWeb.props = null;
  jest.useRealTimers();
  jest.restoreAllMocks();
});

describe('상담 list', () => {
  it('shows threads by topic with the last message and unread count, and starts a new chat', async () => {
    const { calls } = await setup(ROUTES, server(), '/chat');
    expect(await screen.findByText('주방 청소 문의')).toBeTruthy();
    expect(screen.getByText('최종 견적이 도착했어요')).toBeTruthy();
    expect(screen.getByText('2')).toBeTruthy();
    expect(screen.getByText('기타 문의')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '새 상담' }));
    await fireEvent.press(screen.getAllByText('기타 문의').at(-1)!);
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/chat/threads')[0]?.body).toEqual({ topic: 'other' }));
    expect(await screen.findByText('궁금한 점이 있으면 언제든 물어보세요')).toBeTruthy();
  });
});

describe('chat room and payment', () => {
  it('pays a payment request: coupon, amount check, method, Toss page, confirm', async () => {
    const open = jest.spyOn(Linking, 'openURL').mockResolvedValue(undefined);
    const { calls } = await setup(ROUTES, server(), '/chat/t1');
    expect(await screen.findByText('상담이 접수됐어요')).toBeTruthy();
    expect(screen.getByText('50,000원')).toBeTruthy();
    expect(screen.getByText(/방문 일정 1월 11일 \(금\) 오전 10시/)).toBeTruthy();
    expect(screen.getByText('주차는 지하 2층')).toBeTruthy();
    expect(screen.getByText(/47시간 안에 결제해 주세요|48시간 안에 결제해 주세요/)).toBeTruthy();
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/chat/threads/t1/read')).toHaveLength(1));

    await fireEvent.press(screen.getByRole('button', { name: '결제하기' }));
    expect(await screen.findByText('−5,000원')).toBeTruthy();
    expect(screen.getByText('가입 축하 쿠폰')).toBeTruthy();
    expect(screen.queryByText('여름 쿠폰')).toBeNull(); // expired
    await fireEvent.press(screen.getByText('−5,000원'));
    expect(callsTo(calls, 'POST', '/v1/bookings/b1/coupon')[0]?.body).toEqual({ coupon_id: 'c1' });

    expect(await screen.findByText('결제 금액 확인')).toBeTruthy();
    expect(screen.getByText('−5,000원')).toBeTruthy();
    expect(screen.getByText('45,000원')).toBeTruthy();
    await fireEvent.press(lastButton('결제하기'));

    await fireEvent.press(await screen.findByText('계좌이체'));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/checkouts')).toHaveLength(1));
    const checkout = callsTo(calls, 'POST', '/v1/checkouts')[0]!;
    expect(checkout.body).toEqual({
      kind: 'deposit',
      booking_id: 'b1',
      method: 'transfer',
      expected_deposit: 45000,
      expected_final_price: 50000,
      expected_quote_message_id: 'm2',
    });
    expect(checkout.headers.get('Idempotency-Key')).toBeTruthy();

    await waitFor(() => expect(mockWeb.props).not.toBeNull());
    const web = mockWeb.props!;
    expect(web.source.uri).toContain('https://api.test/pay/toss.html?checkout=ck1&channel=test_ck_x&amount=45000');
    expect(web.source.uri).toContain('&app=uzipsapay%3A%2F%2F');
    expect(web.source.uri).toContain('name=%EC%A3%BC%EB%B0%A9+%EC%B2%AD%EC%86%8C');
    expect(web.onShouldStartLoadWithRequest({ url: 'https://pay.toss.im/x' })).toBe(true);
    expect(web.onShouldStartLoadWithRequest({ url: 'ispmobile://TID=1' })).toBe(false);
    await waitFor(() => expect(open).toHaveBeenCalledWith('ispmobile://TID=1'));

    await act(async () => {
      web.onShouldStartLoadWithRequest({ url: 'https://api.test/pay/done.html?paymentId=ck1' });
    });
    expect(await screen.findByText('결제가 완료됐어요')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck1/confirm')[0]?.body).toEqual({ payment_id: 'ck1' });
  });

  it('goes straight to the amount without usable coupons and to Toss with one method; a cancel returns', async () => {
    const { calls } = await setup(ROUTES, server({ coupons: [], methods: ['card'] }), '/chat/t1');
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    expect(await screen.findByText('결제 금액 확인')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/bookings/b1/coupon')).toHaveLength(0);
    await fireEvent.press(lastButton('결제하기'));
    await waitFor(() => expect(mockWeb.props).not.toBeNull());
    expect(json(callsTo(calls, 'POST', '/v1/checkouts')[0]!).expected_deposit).toBe(50000);
    await act(async () => {
      mockWeb.props!.onShouldStartLoadWithRequest({ url: 'https://api.test/pay/done.html?code=USER_CANCEL' });
    });
    expect(await screen.findByText('상담이 접수됐어요')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck1/confirm')).toHaveLength(0);
  });

  it('a coupon covering the whole price confirms without the Toss page', async () => {
    const { calls } = await setup(
      ROUTES,
      server({ coupons: [{ id: 'all', name: '전액 쿠폰', amount: 60000, expires_at: '2099-01-01T00:00:00Z' }] }),
      '/chat/t1',
    );
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    await fireEvent.press(await screen.findByText('−50,000원'));
    expect(await screen.findByText('0원')).toBeTruthy();
    await fireEvent.press(lastButton('결제하기'));
    expect(await screen.findByText('결제가 완료됐어요')).toBeTruthy();
    expect(callsTo(calls, 'GET', '/v1/payments/methods')).toHaveLength(0);
    expect(callsTo(calls, 'POST', '/v1/checkouts')).toHaveLength(0);
  });

  it('closes an expired card and marks an older one as replaced', async () => {
    await setup(
      ROUTES,
      server({
        messages: [
          msg('m3', 'quote', { ...QUOTE_BODY, final_price: 55000, deposit: 55000 }),
          msg('m4', 'system', { code: 'pay_request_expired', params: { hours: 48 } }),
        ],
      }),
      '/chat/t1',
    );
    expect(await screen.findByText('새 견적으로 바뀌었어요')).toBeTruthy();
    expect(screen.getByText('취소된 요청이에요')).toBeTruthy();
    expect(screen.getByText(/결제 기한\(48시간\)이 지나 요청이 취소됐어요/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: '결제하기' })).toBeNull();
  });

  it('shows a paid card as paid and opens the booking from the header', async () => {
    await setup(
      ROUTES,
      server({ messages: [msg('m3', 'system', { code: 'deposit_paid', params: { amount: 50000 } })] }),
      '/chat/t1',
    );
    expect(await screen.findByText('50,000원이 결제됐어요. 예약이 확정됐어요.')).toBeTruthy();
    expect(screen.getAllByText('결제 완료').length).toBeGreaterThan(0);
    await fireEvent.press(await screen.findByRole('button', { name: '예약 보기' }));
    expect(await screen.findByText('확정 금액')).toBeTruthy();
  });

  it('sends text and a photo', async () => {
    const { calls } = await setup(ROUTES, server(), '/chat/t1');
    await fireEvent.changeText(await screen.findByLabelText('메시지를 입력하세요'), '  주차 되나요? ');
    await fireEvent.press(screen.getByRole('button', { name: '보내기' }));
    expect(await screen.findByText('주차 되나요?')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/chat/threads/t1/messages')[0]?.body).toEqual({
      kind: 'text',
      text: '주차 되나요?',
    });
    await fireEvent.press(screen.getByRole('button', { name: '사진 보내기' }));
    await waitFor(() =>
      expect(callsTo(calls, 'POST', '/v1/chat/threads/t1/messages')[1]?.body).toEqual({
        kind: 'photo',
        url: 'https://cdn.test/p.jpg',
      }),
    );
  });
});

describe('payment confirmation', () => {
  it('keeps a payment without an answer pending, then finishes when the server confirms', async () => {
    jest.useFakeTimers();
    let answer: () => { status?: number; body: unknown } = () => ({
      status: 503,
      body: { error: { code: 'unavailable' } },
    });
    const { pending } = await setup(
      ROUTES,
      server({ confirm: () => answer() }),
      '/pay/confirm?checkout=ck1&payment=ck1&booking=b1',
    );
    for (let i = 0; i < 10 && !screen.queryByText(/확인이 끝나기 전에는/); i += 1) {
      await act(async () => {
        await jest.advanceTimersByTimeAsync(1_000);
      });
    }
    expect(screen.getByText(/확인이 끝나기 전에는/)).toBeTruthy();
    expect(JSON.parse(pending.data.get('customer.pay.pending') ?? '{}')).toMatchObject({
      checkout: 'ck1',
      subject: 's',
    });
    answer = () => ({ body: { status: 'paid', booking_id: 'b1' } });
    await act(async () => {
      await jest.advanceTimersByTimeAsync(5_000);
    });
    expect(await screen.findByText('결제가 완료됐어요')).toBeTruthy();
    expect(pending.data.size).toBe(0);
  });

  it('shows a refused payment and a virtual account', async () => {
    await setup(
      ROUTES,
      server({ confirm: () => ({ status: 409, body: { error: { code: 'payment_failed' } } }) }),
      '/pay/confirm?checkout=ck1&payment=ck1',
    );
    expect(await screen.findByText('결제하지 못했어요')).toBeTruthy();
    expect(screen.getByText(/결제가 승인되지 않았어요/)).toBeTruthy();
  });

  it('shows the deposit account the server issued', async () => {
    await setup(
      ROUTES,
      server({
        confirm: () => ({
          body: {
            status: 'awaiting_deposit',
            booking_id: 'b1',
            virtual_account: {
              bank: '국민',
              account_number: '123-45',
              holder: '우집사',
              due: '1월 12일',
              amount: 45000,
            },
          },
        }),
      }),
      '/pay/confirm?checkout=ck1&payment=ck1',
    );
    expect(await screen.findByText('입금 계좌가 준비됐어요')).toBeTruthy();
    expect(screen.getByText('국민 123-45')).toBeTruthy();
    expect(screen.getByText('1월 12일까지 입금해 주세요')).toBeTruthy();
  });
});

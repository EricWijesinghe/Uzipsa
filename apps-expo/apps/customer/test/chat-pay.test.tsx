import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Linking, Platform, Text } from 'react-native';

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
jest.mock('expo-image-manipulator', () => {
  const image = { saveAsync: async () => ({ uri: 'file:///out.jpg', width: 1, height: 1 }), release: () => undefined };
  const context = { resize: () => context, renderAsync: async () => image, release: () => undefined };
  return { SaveFormat: { JPEG: 'jpeg' }, ImageManipulator: { manipulate: () => context } };
});
jest.mock('expo-image-picker', () => ({
  launchImageLibraryAsync: async () => ({
    canceled: false,
    assets: [{ uri: 'file:///p.jpg', fileName: 'p.jpg', mimeType: 'image/jpeg', width: 800, height: 600 }],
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
  pay_due_at: new Date(Date.now() + 47.5 * 3_600_000).toISOString(),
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
    /** Newest page when the chat is longer than one page; the default messages are then the page above. */
    page?: unknown[];
    coupons?: unknown[];
    methods?: string[];
    intent?: Record<string, unknown>;
    confirm?: () => { status?: number; body: unknown };
    /** Body of the payment card m2 (default: paid in full). */
    quote?: Record<string, unknown>;
    booking?: unknown;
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
        if (opts.page && !call.query.includes('before=')) return { body: [...opts.page, ...sent] };
        return {
          body: [
            msg('m1', 'system', { code: 'consultation_received', params: {} }),
            msg('m2', 'quote', opts.quote ?? QUOTE_BODY),
            ...(opts.messages ?? []),
            ...sent,
          ],
        };
      case 'GET /v1/chat/threads/t2/messages':
        return { body: [] };
      case 'POST /v1/chat/threads/t2/messages':
        return { body: msg('g1', 'text', json(call), NOW, 'customer') };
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
        return { body: opts.booking ?? REQUESTED };
      case 'GET /v1/me/coupons':
        return {
          body: opts.coupons ?? [
            { id: 'c1', name: 'welcome_any', amount: 5000, expires_at: '2099-01-01T00:00:00Z' },
            { id: 'c2', name: '여름 쿠폰', amount: 3000, expires_at: '2000-01-01T00:00:00Z' },
          ],
        };
      case 'POST /v1/bookings/b1/coupon': {
        const coupon = json(call).coupon_id;
        const discount = coupon === 'c1' ? 5000 : coupon === 'all' ? 50000 : 0;
        return { body: { ...REQUESTED, coupon_id: coupon, discount, deposit: 50000 - discount } };
      }
      case 'POST /v1/bookings/b1/deposit':
        return { body: { ...REQUESTED, status: 1, coupon_id: 'all', discount: 50000, deposit: 0 } };
      case 'GET /v1/payments/methods':
        return {
          body: (opts.methods ?? ['card', 'transfer']).map((code) => ({
            code,
            flow: 'checkout',
            gateway: 'tosspayments',
          })),
        };
      case 'POST /v1/checkouts':
        return { body: opts.intent ?? INTENT };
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
  it('shows threads by topic with the last message and unread count; 새 상담 opens the empty general chat', async () => {
    const { calls } = await setup(ROUTES, server(), '/chat');
    expect(await screen.findByText('주방 청소 문의')).toBeTruthy();
    expect(screen.getByText('최종 견적이 도착했어요')).toBeTruthy();
    expect(screen.getByText('2')).toBeTruthy();
    // c14b: a general chat without messages is not listed yet, and 새 상담 opens that one instead of a new one.
    expect(screen.queryByText('일반 문의')).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '새 상담' }));
    expect(await screen.findByText(/상담팀이에요\. 무엇을 도와드릴까요\?/)).toBeTruthy();
    expect(screen.getByText('평일 09:00~18:00 · 보통 10분 안에 답변')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/chat/threads')).toHaveLength(0);
    expect(screen.queryByRole('button', { name: '예약 보기' })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '결제·환불 문의' }));
    await waitFor(() =>
      expect(JSON.stringify(callsTo(calls, 'POST', '/v1/chat/threads/t2/messages')[0]?.body)).toContain(
        '결제·환불 문의',
      ),
    );
  });
});

describe('chat room and payment', () => {
  it('pays a payment request: coupon, amount check, method, Toss page, confirm', async () => {
    const open = jest.spyOn(Linking, 'openURL').mockResolvedValue(undefined);
    const { calls } = await setup(ROUTES, server(), '/chat/t1');
    expect(await screen.findByText(/상담이 접수됐어요/)).toBeTruthy();
    expect(screen.getByText('50,000원')).toBeTruthy();
    expect(screen.getByText(/방문 일정 · 1월 11일 \(금\) 오전 10시/)).toBeTruthy();
    expect(screen.getByText('주차는 지하 2층')).toBeTruthy();
    expect(screen.getAllByText(/48시간 안에 결제하지 않으면 요청이 취소돼요/).length).toBeGreaterThan(0);
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/chat/threads/t1/read')).toHaveLength(1));

    await fireEvent.press(screen.getByRole('button', { name: '결제하기' }));
    expect(await screen.findByText('−5,000원')).toBeTruthy();
    expect(screen.getByText(/^가입 축하 쿠폰 · .+까지$/)).toBeTruthy();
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
    expect(await screen.findByText(/상담이 접수됐어요/)).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck1/confirm')).toHaveLength(0);
  });

  it('offers Apple Pay only on iOS: on Android the one method left goes straight to Toss', async () => {
    jest.replaceProperty(Platform, 'OS', 'android');
    const { calls } = await setup(ROUTES, server({ coupons: [], methods: ['card', 'applepay'] }), '/chat/t1');
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    expect(await screen.findByText('결제 금액 확인')).toBeTruthy();
    await fireEvent.press(lastButton('결제하기'));
    await waitFor(() => expect(mockWeb.props).not.toBeNull());
    expect(json(callsTo(calls, 'POST', '/v1/checkouts')[0]!).method).toBe('card');
  });

  it('a DEV_MODE server (empty client key) is paid by its dev gateway without the Toss page', async () => {
    const { calls } = await setup(
      ROUTES,
      server({ coupons: [], methods: ['card'], intent: { ...INTENT, amount: 50000, total: 50000, channel_key: '' } }),
      '/chat/t1',
    );
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    expect(await screen.findByText('결제 금액 확인')).toBeTruthy();
    await fireEvent.press(lastButton('결제하기'));
    expect(await screen.findByText('결제가 완료됐어요')).toBeTruthy();
    expect(mockWeb.props).toBeNull();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck1/confirm')[0]?.body).toEqual({ payment_id: 'ck1' });
  });

  it('a coupon covering the whole price is confirmed by the server without the Toss page', async () => {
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
    const deposit = callsTo(calls, 'POST', '/v1/bookings/b1/deposit');
    expect(deposit).toHaveLength(1);
    expect(deposit[0]?.body).toEqual({
      payment_method_id: null,
      expected_deposit: 0,
      expected_final_price: 50000,
      expected_quote_message_id: 'm2',
    });
    expect(deposit[0]?.headers.get('Idempotency-Key')).toBeTruthy();
    expect(callsTo(calls, 'GET', '/v1/payments/methods')).toHaveLength(0);
    expect(callsTo(calls, 'POST', '/v1/checkouts')).toHaveLength(0);
  });

  it('asks before leaving the Toss page; after a card app it keeps the checkout and asks the server', async () => {
    jest.spyOn(Linking, 'openURL').mockResolvedValue(undefined);
    const { calls, pending } = await setup(ROUTES, server({ coupons: [], methods: ['card'] }), '/chat/t1');
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    await fireEvent.press(await screen.findByText('결제 금액 확인').then(() => lastButton('결제하기')));
    await waitFor(() => expect(mockWeb.props).not.toBeNull());

    await fireEvent.press(screen.getByRole('button', { name: '뒤로' }));
    expect(await screen.findByText('결제 화면을 닫을까요?')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '계속 결제' }));
    expect(pending.data.size).toBe(0);

    expect(mockWeb.props!.onShouldStartLoadWithRequest({ url: 'ispmobile://TID=1' })).toBe(false);
    await fireEvent.press(screen.getByRole('button', { name: '뒤로' }));
    await fireEvent.press(await screen.findByRole('button', { name: '닫기' }));
    expect(await screen.findByText('결제가 완료됐어요')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck1/confirm')[0]?.body).toEqual({ payment_id: 'ck1' });
    expect(pending.data.size).toBe(0);
  });

  it('leaves the Toss page without a confirmation when no card app was opened', async () => {
    const { calls, pending } = await setup(ROUTES, server({ coupons: [], methods: ['card'] }), '/chat/t1');
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    await fireEvent.press(await screen.findByText('결제 금액 확인').then(() => lastButton('결제하기')));
    await waitFor(() => expect(mockWeb.props).not.toBeNull());
    // A payment page link to the app itself is dropped, not opened, and is no hand-off.
    const open = jest.spyOn(Linking, 'openURL').mockResolvedValue(undefined);
    expect(mockWeb.props!.onShouldStartLoadWithRequest({ url: 'uzipsa://pay/confirm?checkout=x&payment=x' })).toBe(
      false,
    );
    expect(open.mock.calls.filter(([u]) => String(u).startsWith('uzipsa'))).toEqual([]);
    await fireEvent.press(screen.getByRole('button', { name: '뒤로' }));
    await fireEvent.press(await screen.findByRole('button', { name: '닫기' }));
    expect(await screen.findByText(/상담이 접수됐어요/)).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck1/confirm')).toHaveLength(0);
    expect(pending.data.size).toBe(0);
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

  it('loads pages above until the payment card is there, so a long chat can still pay', async () => {
    const page = Array.from({ length: 50 }, (_, i) =>
      msg(`x${i}`, 'text', { text: `줄 ${i}` }, new Date(Date.now() - (50 - i) * 1000).toISOString()),
    );
    const { calls } = await setup(ROUTES, server({ page }), '/chat/t1');
    expect(await screen.findByText('줄 49')).toBeTruthy();
    expect(await screen.findByRole('button', { name: '결제하기' })).toBeTruthy();
    const loads = callsTo(calls, 'GET', '/v1/chat/threads/t1/messages');
    expect(loads.some((c) => c.query.includes(`before=${encodeURIComponent(page[0]!.created_at)}`))).toBe(true);
  });

  it('on a resent card only the newest can be paid; the older one closes', async () => {
    const due = new Date(Date.now() + 5 * 3_600_000 - 60_000).toISOString();
    await setup(
      ROUTES,
      server({ messages: [msg('m3', 'quote', { ...QUOTE_BODY, pay_due_at: due }, NOW)] }),
      '/chat/t1',
    );
    expect(await screen.findByText('새 견적으로 바뀌었어요')).toBeTruthy();
    expect(screen.getAllByRole('button', { name: '결제하기' })).toHaveLength(1);
  });

  it('after payment the card shows 결제 완료 (not pressable) and the team line with the amount (c19)', async () => {
    await setup(
      ROUTES,
      server({ messages: [msg('m3', 'system', { code: 'deposit_paid', params: { amount: 45000 } }, NOW)] }),
      '/chat/t1',
    );
    expect(await screen.findByText('45,000원이 결제됐어요. 예약이 확정됐어요.')).toBeTruthy();
    expect(screen.getByText('결제 완료')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '결제하기' })).toBeNull();
    expect(await screen.findByRole('button', { name: '예약 보기' })).toBeTruthy();
  });

  it('closes a resent card whose first deadline has passed', async () => {
    const past = new Date(Date.now() - 60_000).toISOString();
    await setup(
      ROUTES,
      server({ messages: [msg('m3', 'quote', { ...QUOTE_BODY, pay_due_at: past }, NOW)] }),
      '/chat/t1',
    );
    expect(await screen.findByText('취소된 요청이에요')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '결제하기' })).toBeNull();
  });

  it('reloads the chat when the payment request has expired on the server', async () => {
    const route = server({ coupons: [] });
    const { calls } = await setup(
      ROUTES,
      (c) =>
        c.path === '/v1/bookings/b1/deposit' || c.path === '/v1/payments/methods'
          ? { status: 409, body: { error: { code: 'payment_request_expired' } } }
          : route(c),
      '/chat/t1',
    );
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    await fireEvent.press(await screen.findByText('결제 금액 확인').then(() => lastButton('결제하기')));
    expect(await screen.findByText(/결제 기한이 지나 결제할 수 없어요/)).toBeTruthy();
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/chat/threads/t1/messages').length).toBeGreaterThan(1));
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
      { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } },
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
      { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } },
    );
    expect(await screen.findByText('결제하지 못했어요')).toBeTruthy();
    expect(screen.getByText(/결제가 승인되지 않았어요/)).toBeTruthy();
  });

  it('keeps the saved payment when the answer says nothing about it (session, rate limit)', async () => {
    for (const [status, code] of [
      [401, 'unauthorized'],
      [429, 'rate_limited'],
    ] as const) {
      const { pending } = await setup(
        ROUTES,
        server({ confirm: () => ({ status, body: { error: { code } } }) }),
        '/pay/confirm?checkout=ck1&payment=ck1',
        { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } },
      );
      expect(await screen.findByText('결제하지 못했어요')).toBeTruthy();
      expect(JSON.parse(pending.data.get('customer.pay.pending') ?? '{}')).toMatchObject({ checkout: 'ck1' });
    }
  });

  it('ignores a confirmation link that is not the saved checkout, and keeps the saved one', async () => {
    const other = { pendingPay: { checkout: 'ck9', payment: 'ck9', booking: 'b9', subject: 's' } };
    for (const url of ['/pay/confirm?checkout=ck1&payment=ck1', '/pay/confirm', '/pay/confirm?checkout=ck9']) {
      const { calls, pending } = await setup(ROUTES, server(), url, other);
      expect(await screen.findByText('HOME')).toBeTruthy();
      expect(calls.filter((c) => c.path.startsWith('/v1/checkouts'))).toHaveLength(0);
      expect(JSON.parse(pending.data.get('customer.pay.pending') ?? '{}')).toMatchObject({ checkout: 'ck9' });
    }
    const { calls } = await setup(ROUTES, server(), '/pay/confirm?checkout=ck1&payment=ck1');
    expect(await screen.findByText('HOME')).toBeTruthy();
    expect(calls.filter((c) => c.path.startsWith('/v1/checkouts'))).toHaveLength(0);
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
      { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } },
    );
    expect(await screen.findByText('입금 계좌가 준비됐어요')).toBeTruthy();
    expect(screen.getByText('국민 123-45')).toBeTruthy();
    expect(screen.getByText('1월 12일까지 입금해 주세요')).toBeTruthy();
  });
});

describe('deposit first, balance after the work (owner setting deposit_mode percent)', () => {
  const SPLIT = { ...QUOTE_BODY, final_price: 300000, deposit: 30000 };
  const BALANCE_DUE = msg('m5', 'system', { code: 'balance_due', params: { booking_id: 'b1', amount: 270000 } }, NOW);

  it('the payment card asks for the deposit and names the balance; the amount check splits now and later', async () => {
    const { calls } = await setup(
      ROUTES,
      server({
        quote: SPLIT,
        booking: booking({ final_price: 300000, deposit: 30000 }),
        coupons: [],
        methods: ['card'],
      }),
      '/chat/t1',
    );
    expect(await screen.findByText('300,000원')).toBeTruthy();
    expect(screen.getByText(/예약금 30,000원을 먼저 결제하고, 잔금 270,000원은 작업이 끝난 뒤 결제해요/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: '결제하기' })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '예약금 결제하기' }));
    expect(await screen.findByText('결제 금액 확인')).toBeTruthy();
    expect(screen.getByText('작업 후 결제할 잔금')).toBeTruthy();
    expect(screen.getByText('270,000원')).toBeTruthy();
    expect(screen.getByText('지금 결제할 예약금')).toBeTruthy();
    expect(screen.getByText('30,000원')).toBeTruthy();
    await fireEvent.press(lastButton('예약금 결제하기'));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/checkouts')).toHaveLength(1));
    expect(callsTo(calls, 'POST', '/v1/checkouts')[0]?.body).toMatchObject({
      kind: 'deposit',
      expected_deposit: 30000,
      expected_final_price: 300000,
    });
  });

  it('after the work the 잔금 card opens the balance checkout', async () => {
    const { calls } = await setup(
      ROUTES,
      server({
        quote: SPLIT,
        methods: ['card'],
        messages: [msg('m3', 'system', { code: 'deposit_paid', params: { amount: 30000, full: false } }), BALANCE_DUE],
      }),
      '/chat/t1',
    );
    expect(await screen.findByText('잔금 결제')).toBeTruthy();
    expect(screen.getByText('270,000원')).toBeTruthy();
    expect(screen.getByText('작업이 끝났어요. 남은 금액을 결제해 주세요.')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '잔금 결제하기' }));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/checkouts')).toHaveLength(1));
    const checkout = callsTo(calls, 'POST', '/v1/checkouts')[0]!;
    expect(checkout.body).toEqual({ kind: 'balance', booking_id: 'b1', method: 'card' });
    expect(checkout.headers.get('Idempotency-Key')).toBeTruthy();
    await waitFor(() => expect(mockWeb.props).not.toBeNull());
  });

  it('a paid 잔금 shows 결제 완료 and the team line, with no pay button', async () => {
    await setup(
      ROUTES,
      server({
        quote: SPLIT,
        messages: [
          msg('m3', 'system', { code: 'deposit_paid', params: { amount: 30000, full: false } }),
          BALANCE_DUE,
          msg('m6', 'system', { code: 'balance_paid', params: { amount: 270000 } }, NOW),
        ],
      }),
      '/chat/t1',
    );
    expect(await screen.findByText('잔금 270,000원이 결제됐어요. 감사합니다.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '잔금 결제하기' })).toBeNull();
    expect(screen.getAllByText('결제 완료').length).toBe(2);
  });
});

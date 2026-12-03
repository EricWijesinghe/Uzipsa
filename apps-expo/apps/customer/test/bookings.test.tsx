import { describe, expect, it } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Text } from 'react-native';

import { seoulDate } from '@uzipsa/domain';

import Bookings from '../app/(tabs)/bookings';
import Home from '../app/(tabs)/index';
import BookingDetail from '../app/booking/[id]';
import ChatRoom from '../app/chat/[threadId]';
import RequestStatus from '../app/request/[id]';
import VisitNotes from '../app/visit-notes/[id]';
import { booking, callsTo, setup, type Server } from './harness';

const TODAY = seoulDate();
const CONSULT = booking({
  id: 'b1',
  visit_date: '2030-01-10',
  minutes: 120,
  address: { road_address: '서울 마포구 월드컵북로 400', detail: '101호', size_pyeong: 8 },
  visit_notes: { parking: '지하 2층', other: '' },
});
const PAID = booking({
  id: 'b2',
  status: 1,
  visit_date: TODAY,
  start_hour: 14,
  final_price: 50000,
  deposit: 50000,
  paid_amount: 50000,
  discount: 5000,
  coupon_id: 'c1',
  visit_notes: { entry: '1234#', parking: '', other: '' },
});
const DONE = booking({ id: 'b3', status: 3, visit_date: '2025-01-10', paid_amount: 45000, reviewed: false });
const REQUESTED = booking({ id: 'b4', final_price: 60000, deposit: 60000, thread_id: 't4' });
const EXPIRED = booking({
  id: 'b5',
  status: -1,
  visit_date: '2030-02-04',
  start_hour: 14,
  minutes: 120,
  thread_id: 't5',
});
const ALL = [CONSULT, PAID, DONE, REQUESTED, EXPIRED];

const ROUTES = {
  index: Home,
  bookings: Bookings,
  'booking/[id]': BookingDetail,
  'request/[id]': RequestStatus,
  'chat/[threadId]': ChatRoom,
  'visit-notes/[id]': VisitNotes,
  other: () => <Text>OTHER</Text>,
  'service/[code]': () => <Text>SERVICE</Text>,
};

function server(opts: { preview?: unknown; cancel?: () => { status?: number; body?: unknown } } = {}) {
  const route: Server = (call) => {
    const byId = ALL.find((b) => call.path === `/v1/bookings/${b.id}`);
    if (call.method === 'GET' && byId) return { body: byId };
    switch (`${call.method} ${call.path}`) {
      case 'GET /v1/bookings':
        return { body: ALL };
      case 'GET /v1/services':
        return { body: [{ code: 'kitchen', pricing: { type: 'fixed', price: 45000 }, needs_preparation: true }] };
      case 'GET /v1/service-groups':
        return { body: {} };
      case 'GET /v1/content':
        return { body: [] };
      case 'GET /v1/bookings/b1/cancel-preview':
      case 'GET /v1/bookings/b2/cancel-preview':
        return {
          body: opts.preview ?? { can_cancel: true, days_before: 5, paid: 0, fee: 0, refund: 0 },
        };
      case 'POST /v1/bookings/b1/cancel':
      case 'POST /v1/bookings/b2/cancel':
        return opts.cancel?.() ?? { body: {} };
      case 'PUT /v1/bookings/b1/notes':
      case 'PUT /v1/bookings/b2/notes':
        return { body: {} };
      case 'POST /v1/bookings/b3/review':
        return { body: {} };
      case 'GET /v1/chat/threads':
        return { body: [{ id: 't4', topic: 'kitchen', booking_id: 'b4', last_message_at: TODAY }] };
      case 'GET /v1/chat/threads/t4/messages':
        return { body: [] };
      case 'GET /v1/chat/threads/t5/messages':
        return {
          body: [
            {
              id: 'x1',
              thread_id: 't5',
              sender: 'system',
              kind: 'system',
              body: { code: 'pay_request_expired', params: { hours: 48 } },
              created_at: '2030-01-03T00:00:00Z',
            },
          ],
        };
      case 'POST /v1/chat/threads/t4/read':
        return { body: {} };
      default:
        return undefined;
    }
  };
  return route;
}

describe('내 예약', () => {
  it('shows the month with paid days, today picked, and the upcoming bookings with the four status names', async () => {
    await setup(ROUTES, server(), '/bookings');
    expect(await screen.findByText('다가오는 예약')).toBeTruthy();
    // Today's paid visit is listed under the calendar and again among the upcoming ones.
    expect(screen.getAllByText('결제 완료')).toHaveLength(2);
    expect(screen.getByText('상담 중')).toBeTruthy();
    expect(screen.getByText('결제 요청')).toBeTruthy();
    // Done and cancelled visits are not upcoming.
    expect(screen.queryByText('서비스 완료')).toBeNull();
    expect(screen.queryByText('매칭 완료')).toBeNull();
    // 희망 stays until the visit is paid, also on a payment request.
    expect(screen.getAllByText(/^희망 1월 10일/)).toHaveLength(2);
    expect(screen.getByLabelText(`${TODAY}, 1건`).props.accessibilityState).toMatchObject({ selected: true });
    await fireEvent.press(screen.getByRole('button', { name: '다음 달' }));
    await fireEvent.press(screen.getByRole('button', { name: '오늘' }));
    expect(screen.getAllByText('결제 완료')).toHaveLength(2);
    await fireEvent.press(screen.getAllByText('결제 완료')[0]!);
    expect(await screen.findByText('예약 상세')).toBeTruthy();
  });

  it('a payment request opens its chat, where the card is (c25 → c15)', async () => {
    await setup(ROUTES, server(), '/bookings');
    await fireEvent.press(await screen.findByText('결제 요청'));
    expect(await screen.findByRole('button', { name: '예약 보기' })).toBeTruthy();
  });

  it('home shows the next open booking with its D-day', async () => {
    await setup(ROUTES, server(), '/');
    expect(await screen.findByText(/다가오는 예약 · D-0/)).toBeTruthy();
  });

  it('the home card opens its chat with 상담 열기 (c05 → c15)', async () => {
    const base = server();
    const route: Server = (call) =>
      call.method === 'GET' && call.path === '/v1/chat/threads'
        ? { body: [{ id: 't4', topic: 'kitchen', booking_id: 'b2', last_message_at: TODAY }] }
        : base(call);
    const { calls } = await setup(ROUTES, route, '/');
    await fireEvent.press(await screen.findByRole('button', { name: '상담 열기' }));
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/chat/threads/t4/messages').length).toBeGreaterThan(0));
  });

  it('내 쿠폰함 swaps home to the member coupons in place (c05a)', async () => {
    const base = server();
    const route: Server = (call) =>
      call.method === 'GET' && call.path === '/v1/me/coupons'
        ? {
            body: [
              { id: 'k1', name: '봄맞이 쿠폰', amount: 5000, expires_at: '2099-12-31T00:00:00Z' },
              { id: 'k2', name: '후기 쿠폰', amount: 3000, expires_at: '2099-01-31T00:00:00Z', used_booking_id: 'b3' },
            ],
          }
        : base(call);
    await setup(ROUTES, route, '/');
    await fireEvent.press(await screen.findByRole('tab', { name: '내 쿠폰함' }));
    expect(await screen.findByText('사용할 수 있는 쿠폰 1장')).toBeTruthy();
    expect(screen.getByText('5,000원')).toBeTruthy();
    expect(screen.getByText('봄맞이 쿠폰 · 모든 서비스 · 12월 31일까지')).toBeTruthy();
    expect(screen.getByText('후기 쿠폰 · 사용 완료')).toBeTruthy();
    expect(screen.queryByText(/다가오는 예약/)).toBeNull();
    await fireEvent.press(screen.getByRole('tab', { name: '전체' }));
    expect(await screen.findByText(/다가오는 예약 · D-0/)).toBeTruthy();
  });
});

describe('request status', () => {
  it('shows the wished visit and the estimate in two lines, ticks tools, and cancels at once (c13, c13a)', async () => {
    const { calls } = await setup(ROUTES, server(), '/request/b1');
    expect(await screen.findByText('상담팀이 견적을 준비하고 있어요')).toBeTruthy();
    expect(screen.getByText('예상 금액 45,000원 · 금액과 방문 날짜는 상담 후 확정돼요.')).toBeTruthy();
    expect(screen.getByText('상담 중')).toBeTruthy();
    expect(screen.getByText('희망 1월 10일 (목)\n오전 9시~10시')).toBeTruthy();
    expect(screen.getByText('주방 청소 · 약 2시간')).toBeTruthy();
    expect(screen.getByText('예약 확정')).toBeTruthy();
    expect(screen.getByText('결제하면 확정돼요')).toBeTruthy();
    expect(screen.queryByText('상담요청')).toBeNull();
    expect(screen.queryByText(/전후 사진/)).toBeNull();
    expect(screen.getByText('서울 마포구 월드컵북로 400 · 101호 · 8평')).toBeTruthy();
    expect(screen.getByText('지하 2층')).toBeTruthy();
    expect(screen.getByText('0 / 7')).toBeTruthy();
    await fireEvent.press(screen.getByRole('checkbox', { name: '청소기' }));
    expect(screen.getByText('1 / 7')).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: '요청 취소' }));
    expect(await screen.findByText('상담 요청을 취소할까요?')).toBeTruthy();
    expect(screen.getByText('아직 결제 전이라 바로 취소돼요. 필요하시면 다시 신청할 수 있어요.')).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: '요청 취소' }).at(-1)!);
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/bookings/b1/cancel')[0]?.body).toEqual({ accepted_fee: 0 }));
    expect(callsTo(calls, 'POST', '/v1/bookings/b1/cancel')[0]?.headers.get('Idempotency-Key')).toBeTruthy();
    expect(await screen.findByText('상담 요청을 취소했어요')).toBeTruthy();
    expect(callsTo(calls, 'GET', '/v1/bookings/b1/cancel-preview')).toHaveLength(0);
  });

  it('keeps the request when the cancel window is closed with 닫기', async () => {
    const { calls } = await setup(ROUTES, server(), '/request/b1');
    await fireEvent.press(await screen.findByRole('button', { name: '요청 취소' }));
    await fireEvent.press(await screen.findByRole('button', { name: '닫기' }));
    expect(callsTo(calls, 'POST', '/v1/bookings/b1/cancel')).toHaveLength(0);
  });

  it('writes the visit request in one text, chips adding their sentence (c13b)', async () => {
    const { calls } = await setup(ROUTES, server(), '/request/b1');
    await fireEvent.press(await screen.findByText('방문 요청사항'));
    expect(await screen.findByText('기사님이 방문 전에 알아야 할 내용을 적어 주세요.')).toBeTruthy();
    expect(screen.getByDisplayValue('지하 2층')).toBeTruthy();
    expect(screen.getByText('5 / 500')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '반려동물이 있어요' }));
    expect(screen.getByDisplayValue('지하 2층 반려동물이 있어요.')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() =>
      expect(callsTo(calls, 'PUT', '/v1/bookings/b1/notes')[0]?.body).toEqual({
        entry: '',
        parking: '',
        other: '지하 2층 반려동물이 있어요.',
      }),
    );
    expect(await screen.findByText('요청사항을 저장했어요')).toBeTruthy();
  });

  it('after a payment request shows the price and opens its chat', async () => {
    await setup(ROUTES, server(), '/request/b4');
    expect(await screen.findByText('60,000원')).toBeTruthy();
    expect(screen.getByText(/결제 기한이 지나면 요청이 취소돼요/)).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '상담 열기' }));
    expect(await screen.findByRole('button', { name: '예약 보기' })).toBeTruthy();
  });
});

describe('booking detail', () => {
  it('cancels a paid booking with the fee in the amount dialog, previewing again when the fee changed (c20a)', async () => {
    let tries = 0;
    const { calls } = await setup(
      ROUTES,
      server({
        preview: { can_cancel: true, days_before: 1, percent: 20, paid: 50000, fee: 10000, refund: 40000 },
        cancel: () => (tries++ === 0 ? { status: 409, body: { error: { code: 'fee_changed' } } } : { body: {} }),
      }),
      '/booking/b2',
    );
    expect(await screen.findByText('50,000원')).toBeTruthy();
    expect(screen.getByText('경찰·응급')).toBeTruthy();
    expect(screen.getByText('112')).toBeTruthy();
    expect(await screen.findByText('준비물 체크')).toBeTruthy();
    expect(screen.getByText('0 / 7')).toBeTruthy();
    await fireEvent.press(screen.getByRole('checkbox', { name: '청소기' }));
    expect(screen.getByText('1 / 7')).toBeTruthy();
    expect(screen.queryByText('일정 변경')).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '예약 취소' }));
    expect(await screen.findByText('방문 1일 전 취소 · 취소 수수료 20%')).toBeTruthy();
    expect(screen.getByText('10,000원')).toBeTruthy();
    expect(screen.getByText('40,000원')).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: '예약 취소' }).at(-1)!);
    expect(await screen.findByText(/취소 수수료가 바뀌었어요/)).toBeTruthy();
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/bookings/b2/cancel-preview')).toHaveLength(2));
    await fireEvent.press(screen.getAllByRole('button', { name: '예약 취소' }).at(-1)!);
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/bookings/b2/cancel')).toHaveLength(2));
    expect(callsTo(calls, 'POST', '/v1/bookings/b2/cancel')[1]?.body).toEqual({ accepted_fee: 10000 });
    expect(await screen.findByText('다가오는 예약')).toBeTruthy();
  });

  it('a free cancel says so and gives the coupon back', async () => {
    await setup(
      ROUTES,
      server({ preview: { can_cancel: true, days_before: 5, paid: 50000, fee: 0, refund: 50000 } }),
      '/booking/b2',
    );
    await fireEvent.press(await screen.findByRole('button', { name: '예약 취소' }));
    expect(await screen.findByText('방문 2일 전까지라 수수료 없이 취소돼요.')).toBeTruthy();
    expect(screen.getByText('환불 금액')).toBeTruthy();
    expect(screen.getByText('사용한 쿠폰(5,000원)도 돌려 드려요.')).toBeTruthy();
  });

  it('a request closed by the payment deadline gives the reason and asks again for the same service (c24a)', async () => {
    await setup(ROUTES, server(), '/booking/b5');
    expect(await screen.findByText('결제 기한(48시간)이 지나 요청이 취소됐어요')).toBeTruthy();
    expect(screen.getByText('결제 전이라 청구된 금액은 없어요. 필요하시면 다시 신청해 주세요.')).toBeTruthy();
    expect(screen.getByText('취소')).toBeTruthy();
    expect(screen.getByText(/오후 2시~4시/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: '예약 취소' })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '다시 신청하기' }));
    expect(await screen.findByText('SERVICE')).toBeTruthy();
  });

  it('opens the visit request from the paid booking and keeps the door code it had', async () => {
    const { calls } = await setup(ROUTES, server(), '/booking/b2');
    await fireEvent.press(await screen.findByText('방문 요청사항'));
    await fireEvent.changeText(await screen.findByLabelText('방문 요청사항'), '주차는 지하 2층');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() =>
      expect(callsTo(calls, 'PUT', '/v1/bookings/b2/notes')[0]?.body).toEqual({
        entry: '1234#',
        parking: '',
        other: '주차는 지하 2층',
      }),
    );
  });

  it('asks for a review once the service is done', async () => {
    const { calls } = await setup(ROUTES, server(), '/booking/b3');
    expect(await screen.findByText('청소는 어떠셨나요?')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '예약 취소' })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '청소는 어떠셨나요? 후기 쓰기' }));
    expect(screen.getAllByRole('button', { name: '후기 남기기' }).at(-1)!.props.accessibilityState).toMatchObject({
      disabled: true,
    });
    await fireEvent.press(screen.getByRole('radio', { name: '별 5개' }));
    await fireEvent.changeText(screen.getByLabelText('좋았던 점이나 아쉬운 점을 알려 주세요'), ' 깨끗해요 ');
    await fireEvent.press(screen.getAllByRole('button', { name: '후기 남기기' }).at(-1)!);
    await waitFor(() =>
      expect(callsTo(calls, 'POST', '/v1/bookings/b3/review')[0]?.body).toEqual({
        rating: 5,
        body: '깨끗해요',
        photos: [],
      }),
    );
    expect(await screen.findByText('후기를 남겨 주셔서 고마워요')).toBeTruthy();
  });
});

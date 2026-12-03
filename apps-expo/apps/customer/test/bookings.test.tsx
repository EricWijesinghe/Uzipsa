import { describe, expect, it } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Text } from 'react-native';

import { seoulDate } from '@uzipsa/domain';

import Bookings from '../app/(tabs)/bookings';
import Home from '../app/(tabs)/index';
import BookingDetail from '../app/booking/[id]';
import ChatRoom from '../app/chat/[threadId]';
import RequestStatus from '../app/request/[id]';
import { booking, callsTo, setup, type Server } from './harness';

const TODAY = seoulDate();
const CONSULT = booking({ id: 'b1', visit_date: '2030-01-10' });
const PAID = booking({
  id: 'b2',
  status: 1,
  visit_date: TODAY,
  start_hour: 14,
  final_price: 50000,
  deposit: 50000,
  paid_amount: 50000,
  visit_notes: { entry: '1234#', parking: '', other: '' },
});
const DONE = booking({ id: 'b3', status: 3, visit_date: '2025-01-10', paid_amount: 45000, reviewed: false });
const REQUESTED = booking({ id: 'b4', final_price: 60000, deposit: 60000 });
const ALL = [CONSULT, PAID, DONE, REQUESTED];

const ROUTES = {
  index: Home,
  bookings: Bookings,
  'booking/[id]': BookingDetail,
  'request/[id]': RequestStatus,
  'chat/[threadId]': ChatRoom,
  other: () => <Text>OTHER</Text>,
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
      case 'PUT /v1/bookings/b2/notes':
        return { body: {} };
      case 'POST /v1/bookings/b3/review':
        return { body: {} };
      case 'GET /v1/chat/threads':
        return { body: [{ id: 't4', topic: 'kitchen', booking_id: 'b4', last_message_at: TODAY }] };
      case 'GET /v1/chat/threads/t4/messages':
        return { body: [] };
      case 'POST /v1/chat/threads/t4/read':
        return { body: {} };
      default:
        return undefined;
    }
  };
  return route;
}

describe('내 예약', () => {
  it('lists bookings with the V1 status names, 희망 for unpriced requests, and paid days on the calendar', async () => {
    await setup(ROUTES, server(), '/bookings');
    expect(await screen.findByText('상담 중')).toBeTruthy();
    expect(screen.getByText('결제 요청')).toBeTruthy();
    expect(screen.getByText('결제 완료')).toBeTruthy();
    expect(screen.getByText('서비스 완료')).toBeTruthy();
    expect(screen.getByText(/^희망 1월 10일/)).toBeTruthy();
    expect(screen.queryByText('매칭 완료')).toBeNull();
    await fireEvent.press(screen.getByLabelText(`${TODAY}, 1건`));
    expect(screen.queryByText('상담 중')).toBeNull();
    expect(screen.getByText('결제 완료')).toBeTruthy();
    await fireEvent.press(screen.getByText('결제 완료'));
    expect(await screen.findByText('예약 상세')).toBeTruthy();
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
  it('shows the estimate while staff prepare the price, and cancels for free with a reason', async () => {
    const { calls } = await setup(ROUTES, server(), '/request/b1');
    expect(await screen.findByText('상담팀이 견적을 준비하고 있어요')).toBeTruthy();
    expect(screen.getByText('45,000원')).toBeTruthy();
    expect(screen.getByText('상담요청')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '예약 취소' }));
    expect(await screen.findByText('예약을 취소할까요?')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '일정이 맞지 않아요' }));
    await fireEvent.press(screen.getAllByRole('button', { name: '예약 취소' }).at(-1)!);
    await waitFor(() =>
      expect(callsTo(calls, 'POST', '/v1/bookings/b1/cancel')[0]?.body).toEqual({
        accepted_fee: 0,
        reason: 'schedule',
      }),
    );
    expect(callsTo(calls, 'POST', '/v1/bookings/b1/cancel')[0]?.headers.get('Idempotency-Key')).toBeTruthy();
    expect(await screen.findByText('예약이 취소됐어요')).toBeTruthy();
  });

  it('after a payment request shows the price and opens its chat', async () => {
    await setup(ROUTES, server(), '/request/b4');
    expect(await screen.findByText('60,000원')).toBeTruthy();
    expect(screen.getByText(/결제 기한이 지나면 요청이 취소돼요/)).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '상담 채팅 보기' }));
    expect(await screen.findByText('궁금한 점이 있으면 언제든 물어보세요')).toBeTruthy();
  });
});

describe('booking detail', () => {
  it('cancels a paid booking with the fee, previewing again when the fee changed', async () => {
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
    expect(screen.getByText('112 경찰·응급')).toBeTruthy();
    expect(screen.getByText('방문 전에 준비해 주세요')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '예약 취소' }));
    expect(await screen.findByText(/취소 수수료 10,000원이 적용되고 40,000원이 환불돼요/)).toBeTruthy();
    expect(screen.getByText('방문 1일 전 취소 · 취소 수수료 20%')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '수수료 10,000원 확인하고 취소' }));
    expect(await screen.findByText(/취소 수수료가 바뀌었어요/)).toBeTruthy();
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/bookings/b2/cancel-preview')).toHaveLength(2));
    await fireEvent.press(screen.getByRole('button', { name: '수수료 10,000원 확인하고 취소' }));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/bookings/b2/cancel')).toHaveLength(2));
    expect(callsTo(calls, 'POST', '/v1/bookings/b2/cancel')[1]?.body).toEqual({ accepted_fee: 10000 });
  });

  it('saves the notes for the team', async () => {
    const { calls } = await setup(ROUTES, server(), '/booking/b2');
    expect(await screen.findByDisplayValue('1234#')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('주차'), '지하 2층');
    await fireEvent.press(screen.getByRole('button', { name: '저장' }));
    await waitFor(() =>
      expect(callsTo(calls, 'PUT', '/v1/bookings/b2/notes')[0]?.body).toEqual({
        entry: '1234#',
        parking: '지하 2층',
        other: '',
      }),
    );
    expect(await screen.findByText('요청사항을 저장했어요')).toBeTruthy();
  });

  it('asks for a review once the service is done', async () => {
    const { calls } = await setup(ROUTES, server(), '/booking/b3');
    expect(await screen.findByText('청소는 어떠셨나요?')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '예약 취소' })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '후기 남기기' }));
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

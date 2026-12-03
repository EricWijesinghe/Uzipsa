import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Share, Text } from 'react-native';

import TabsLayout from '../app/(tabs)/_layout';
import Bookings from '../app/(tabs)/bookings';
import Chat from '../app/(tabs)/chat';
import Home from '../app/(tabs)/index';
import More from '../app/(tabs)/more';
import Schedule from '../app/book/schedule';
import BookingDetail from '../app/booking/[id]';
import Export from '../app/more/export';
import Notifications from '../app/notifications';
import PayReturn from '../app/pay-return';
import PayConfirm from '../app/pay/confirm';
import RequestStatus from '../app/request/[id]';
import { setDraft } from '../src/draft';
import { booking, callsTo, setup, type Server } from './harness';

jest.mock('expo-image-manipulator', () => {
  const image = { saveAsync: async () => ({ uri: 'file:///out.jpg', width: 1, height: 1 }), release: () => undefined };
  const context = { resize: () => context, renderAsync: async () => image, release: () => undefined };
  return { SaveFormat: { JPEG: 'jpeg' }, ImageManipulator: { manipulate: () => context } };
});
jest.mock('expo-image-picker', () => ({
  launchImageLibraryAsync: async () => ({
    canceled: false,
    assets: [{ uri: 'file:///r.jpg', fileName: null, mimeType: null, width: 800, height: 600 }],
  }),
}));

const DONE = booking({ id: 'b3', status: 3, paid_amount: 45000, reviewed: false });
let failing = true;

const server: Server = (call) => {
  switch (`${call.method} ${call.path}`) {
    case 'GET /v1/bookings/b3':
      return { body: DONE };
    case 'GET /v1/bookings/b5':
      return failing ? { status: 500, body: { error: { code: 'internal' } } } : { body: booking({ id: 'b5' }) };
    case 'POST /v1/uploads':
      return { body: { url: 'https://cdn.test/r.jpg' } };
    case 'POST /v1/bookings/b3/review':
      return { body: {} };
    case 'GET /v1/me/notifications':
      return call.query.includes('cursor=n2')
        ? { body: [{ id: 'n2', title: { ko: '두 번째 알림' } }] }
        : { body: [{ id: 'n1', title: '첫 알림', body: '내용' }], headers: { 'X-Next-Cursor': 'n2' } };
    case 'POST /v1/me/notifications/read':
      return { status: 500, body: { error: { code: 'internal' } } };
    case 'GET /v1/me/export':
      return { body: { name: '김고객' } };
    case 'GET /v1/slots':
      return { body: [{ start_hour: 9, available: true }] };
    case 'POST /v1/checkouts/ck1/confirm':
      return { body: { status: 'paid', booking_id: 'b1' } };
    case 'GET /v1/chat/threads':
    case 'GET /v1/bookings':
    case 'GET /v1/content':
    case 'GET /v1/services':
      return { body: [] };
    case 'GET /v1/service-groups':
      return { body: {} };
    default:
      return undefined;
  }
};

const ROUTES = {
  index: () => <Text>HOME</Text>,
  'booking/[id]': BookingDetail,
  'request/[id]': RequestStatus,
  notifications: Notifications,
  'more/export': Export,
  'book/schedule': Schedule,
  'pay-return': PayReturn,
  'pay/confirm': PayConfirm,
};

afterEach(() => {
  jest.restoreAllMocks();
});

const SAVED = { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } };

describe('edges', () => {
  it('adds review photos (up to five) and sends them', async () => {
    const { calls } = await setup(ROUTES, server, '/booking/b3');
    await fireEvent.press(await screen.findByRole('button', { name: '청소는 어떠셨나요? 후기 쓰기' }));
    await fireEvent.press(screen.getByRole('button', { name: '사진 추가' }));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/uploads')).toHaveLength(1));
    await fireEvent.press(screen.getByRole('radio', { name: '별 4개' }));
    await fireEvent.press(screen.getAllByRole('button', { name: '후기 남기기' }).at(-1)!);
    await waitFor(() =>
      expect(callsTo(calls, 'POST', '/v1/bookings/b3/review')[0]?.body).toEqual({
        rating: 4,
        body: '',
        photos: ['https://cdn.test/r.jpg'],
      }),
    );
  });

  it('shows an error with retry while a booking cannot load', async () => {
    failing = true;
    await setup(ROUTES, server, '/request/b5');
    await fireEvent.press(await screen.findByRole('button', { name: '다시 시도' }));
    failing = false;
    await fireEvent.press(await screen.findByRole('button', { name: '다시 시도' }));
    expect(await screen.findByText('상담팀이 견적을 준비하고 있어요')).toBeTruthy();
  });

  it('pages alerts and survives a failed read mark', async () => {
    await setup(ROUTES, server, '/notifications');
    expect(await screen.findByText('첫 알림')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '더 보기' }));
    expect(await screen.findByText('두 번째 알림')).toBeTruthy();
  });

  it('shares the data export', async () => {
    const share = jest.spyOn(Share, 'share').mockResolvedValue({ action: 'sharedAction', activityType: undefined });
    await setup(ROUTES, server, '/more/export');
    await fireEvent.press(await screen.findByRole('button', { name: '내려받기 요청' }));
    await waitFor(() => expect(share).toHaveBeenCalledWith({ message: expect.stringContaining('"name": "김고객"') }));
  });

  it('moves the wished-day calendar by month', async () => {
    setDraft({ service: 'kitchen', quote: false, needsPrep: false, unitIndex: null, estimate: null });
    await setup(ROUTES, server, '/book/schedule');
    setDraft({ service: 'kitchen', quote: false, needsPrep: false, unitIndex: null, estimate: null });
    await fireEvent.press((await screen.findAllByRole('button', { name: '변경' }))[0]!);
    expect(screen.getByText('내일부터 고를 수 있어요.')).toBeTruthy();
    const month = async () => (await screen.findByText(/^\d{4}년 \d+월$/)).props.children as string;
    const before = await month();
    await fireEvent.press(screen.getByRole('button', { name: '다음 달 ›' }));
    await fireEvent.press(screen.getByRole('button', { name: '다음 달 ›' }));
    await fireEvent.press(screen.getByRole('button', { name: '‹ 이전 달' }));
    expect(await month()).not.toBe(before);
    await fireEvent.press(screen.getByRole('button', { name: /선택$/ }));
    expect(screen.queryByText('내일부터 고를 수 있어요.')).toBeNull();
  });

  it('resumes the confirmation after the web Toss page, and goes home after a failure', async () => {
    const { calls } = await setup(ROUTES, server, '/pay-return?paymentId=ck1', SAVED);
    expect(await screen.findByText('결제가 완료됐어요')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck1/confirm')).toHaveLength(1);
  });

  it('sends a failed web payment home with a message and drops the saved checkout', async () => {
    const { pending } = await setup(ROUTES, server, '/pay-return?paymentId=ck1&code=REJECT_CARD', SAVED);
    expect(await screen.findByText('HOME')).toBeTruthy();
    expect(await screen.findByText(/결제가 승인되지 않았어요/)).toBeTruthy();
    expect(pending.data.size).toBe(0);
  });

  it('ignores a web return for a checkout the app did not save', async () => {
    const { pending } = await setup(ROUTES, server, '/pay-return?paymentId=ck2&code=REJECT_CARD', SAVED);
    expect(await screen.findByText('HOME')).toBeTruthy();
    expect(screen.queryByText(/결제가 승인되지 않았어요/)).toBeNull();
    expect(pending.data.size).toBe(1);
    const { calls } = await setup(ROUTES, server, '/pay-return?paymentId=ck2', SAVED);
    expect(await screen.findByText('HOME')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts/ck2/confirm')).toHaveLength(0);
  });

  it('asks again on start about a payment left pending for this member', async () => {
    await setup(
      {
        '(tabs)/_layout': TabsLayout,
        '(tabs)/index': Home,
        '(tabs)/bookings': Bookings,
        '(tabs)/chat': Chat,
        '(tabs)/more': More,
        'pay/confirm': PayConfirm,
      },
      server,
      '/',
      { pendingPay: { checkout: 'ck1', payment: 'ck1', booking: 'b1', subject: 's' } },
    );
    expect(await screen.findByText('결제가 완료됐어요')).toBeTruthy();
  });
});

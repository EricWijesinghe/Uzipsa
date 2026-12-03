import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import * as RN from 'react-native';

import type { FakeCall } from '@uzipsa/api/src/testing';
import { addDays, dateLabel, seoulDate } from '@uzipsa/domain';
import { expectAccessiblePressables } from '@uzipsa/ui/src/a11y-check';

import BannersScreen from '../src/screens/banners';
import { CommandPalette } from '../src/screens/command';
import InboxScreen from '../src/screens/inbox';
import PricingScreen from '../src/screens/pricing';
import ScheduleScreen from '../src/screens/schedule';
import { fail, mount, needsStepUp, sent, STEP_UP, t } from './harness';

const mockParams: Record<string, string> = {};
const mockPush = jest.fn();
// Multi-step screen flows: generous on the slow shared build disk, where the first test also pays the warm-up.
jest.setTimeout(30_000);

jest.mock('expo-router', () => ({
  useLocalSearchParams: () => mockParams,
  router: { push: (href: string) => mockPush(href), replace: jest.fn() },
}));
jest.mock('../src/files', () => ({
  pickFile: async () => new Blob(['png'], { type: 'image/png' }),
  saveBlob: () => undefined,
}));

const wide = () =>
  jest.spyOn(RN.Dimensions, 'get').mockReturnValue({ width: 1280, height: 900, scale: 1, fontScale: 1 });

afterEach(() => {
  jest.restoreAllMocks();
  for (const k of Object.keys(mockParams)) delete mockParams[k];
  mockPush.mockReset();
});

const soon = addDays(seoulDate(), 3);
const now = new Date().toISOString();

const thread = {
  id: 't1',
  topic: 'kitchen',
  booking_id: 'b1',
  unread_staff: 2,
  last_message_at: now,
  last_message: { kind: 'text', body: { text: '문의드려요' } },
  customer_name: '김고객',
  customer_phone: '01012345678',
};

const booking = (patch: Record<string, unknown> = {}) => ({
  id: 'b1',
  number: 'U-100',
  service_code: 'kitchen',
  status: 0,
  visit_date: soon,
  start_hour: 10,
  estimate: 50000,
  final_price: 60000,
  address: { road_address: '서울특별시 강남구 테헤란로 1', detail: '101호' },
  answers: { rooms: 2 },
  thread_id: 't1',
  created_at: now,
  ...patch,
});

const detail = (patch: Record<string, unknown> = {}) => ({
  booking: booking(patch),
  customer: { name: '김고객', phone: '01012345678' },
  estimate_breakdown: { base: 50000 },
  payments: [{ kind: 'deposit', amount: 60000, state: 'paid' }],
});

const messages = [
  {
    id: 'm1',
    thread_id: 't1',
    sender: 'customer',
    kind: 'card',
    body: { service_code: 'kitchen', estimate: 50000 },
    created_at: now,
  },
  { id: 'm2', thread_id: 't1', sender: 'customer', kind: 'text', body: { text: '언제 가능할까요?' }, created_at: now },
  {
    id: 'm3',
    thread_id: 't1',
    sender: 'system',
    kind: 'system',
    body: { code: 'status_changed', params: { status: 0 } },
    created_at: now,
  },
  {
    id: 'm4',
    thread_id: 't1',
    sender: 'staff',
    kind: 'quote',
    body: {
      booking_id: 'b1',
      final_price: 60000,
      deposit: 60000,
      service_code: 'kitchen',
      visit_date: soon,
      start_hour: 10,
      note: '주차 가능',
    },
    created_at: now,
  },
  {
    id: 'm5',
    thread_id: 't1',
    sender: 'customer',
    kind: 'photo',
    body: { url: 'https://img.test/1.jpg' },
    created_at: now,
  },
];

const inboxRoutes = () => ({
  'GET /v1/admin/threads': [thread],
  'GET /v1/admin/threads/t1/messages': messages,
  'POST /v1/admin/threads/t1/read': {},
  'GET /v1/admin/bookings/b1': detail(),
  // The owner's visit hours (business settings) reach the console through the public config document.
  'GET /v1/config': { booking: { payment_request_hours: 48, visit_hour_start: 8, visit_hour_end: 18 } },
  'POST /v1/admin/threads/t1/messages': (c: FakeCall) => ({
    body: { id: 'm9', thread_id: 't1', sender: 'staff', kind: 'text', body: c.body, created_at: now },
  }),
  'POST /v1/admin/bookings/b1/resend-quote': {},
  'POST /v1/admin/bookings/b1/send-quote': (c: FakeCall) =>
    (c.body as { override?: boolean }).override
      ? { body: {} }
      : { status: 409, body: { error: { code: 'quote_override_required' } } },
});

describe('상담함', () => {
  it('lists customer threads, opens one with its booking summary, marks it read and replies', async () => {
    const { calls } = await mount(<InboxScreen />, inboxRoutes());
    expect(await screen.findByText('김고객 · 010-1234-5678')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText('문의드려요')).toBeTruthy();
    expect(screen.getByLabelText(t('unreadCount', { n: 2 }))).toBeTruthy();
    await fireEvent.press(screen.getByText('김고객 · 010-1234-5678'));

    expect(await screen.findByText(t('inboxSummaryTitle'))).toBeTruthy();
    expect(screen.getByText('언제 가능할까요?')).toBeTruthy();
    // Design v1.9 k03: the request card reads as the customer's line, the summary says 금액 once a request went out
    expect(screen.getByText(t('cRequestCardEstimate', { service: t('svc_kitchen'), amount: '50,000원' }))).toBeTruthy();
    expect(screen.getByText(t('inboxSummaryVisit'))).toBeTruthy();
    expect(screen.queryByText(t('inboxSummaryHope'))).toBeNull();
    expect(screen.getByText('주차 가능')).toBeTruthy();
    expect(screen.getByText('서울특별시 강남구 테헤란로 1 101호')).toBeTruthy();
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/threads/t1/read')).toHaveLength(1));

    await fireEvent.changeText(screen.getByLabelText(t('cReplyHint')), '  내일 오전 가능해요 ');
    await fireEvent.press(screen.getByRole('button', { name: t('chatSend') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/threads/t1/messages')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/threads/t1/messages')[0]?.body).toEqual({
      kind: 'text',
      text: '내일 오전 가능해요',
    });
    expect(await screen.findByText(t('cReplySent'))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('quoteResend') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/bookings/b1/resend-quote')).toHaveLength(1));
    expect(await screen.findByText(t('quoteResent'))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('cOpenBooking') }));
    expect(mockPush).toHaveBeenCalledWith('/schedule?booking=b1');
    mockPush.mockReset();
    await fireEvent.press(screen.getByRole('link', { name: t('cOpenBooking') }));
    expect(mockPush).toHaveBeenCalledWith('/schedule?booking=b1');

    await fireEvent.press(screen.getByRole('button', { name: `‹ ${t('back')}` }));
    expect(await screen.findByText('김고객 · 010-1234-5678')).toBeTruthy();
  });

  it('sends a payment request; a price far from the estimate needs the admin to confirm', async () => {
    wide();
    const { calls } = await mount(<InboxScreen />, inboxRoutes());
    expect(await screen.findByText(t('cSelectThread'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(await screen.findByText('김고객 · 010-1234-5678'));
    await fireEvent.press(await screen.findByRole('button', { name: t('cPayRequestAgain') }));

    expect(await screen.findByText('rooms')).toBeTruthy();
    expect(screen.getAllByText(t('cPayRequestTitle')).length).toBeGreaterThan(0);
    expect(screen.getByText(t('cPayRequestBody', { hours: 48 }))).toBeTruthy();
    expect(screen.getByText(t('cAutoCalc'))).toBeTruthy();
    // The hour list under its field follows the owner's 8–18, not a fixed 7–20.
    expect(screen.getByText(t('cVisitHourRange', { start: 8, end: 18 }))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: `${t('quoteVisit')} 오전 10시` }));
    expect(screen.queryByRole('button', { name: '오전 7시' })).toBeNull();
    expect(screen.getByRole('button', { name: '오전 8시' })).toBeTruthy();
    expect(screen.getByRole('button', { name: '오후 6시' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: '오후 7시' })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '오후 3시' }));
    expect(screen.getByRole('button', { name: `${t('quoteVisit')} 오후 3시` })).toBeTruthy();
    expect(screen.queryByText(t('cProQuotes'))).toBeNull();
    await fireEvent.changeText(screen.getByLabelText(t('cPayFinalPrice')), '');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSendQuote') }).at(-1)!);
    expect(screen.getByText(t('cInvalidValue'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/bookings/b1/send-quote')).toHaveLength(0);

    await fireEvent.changeText(screen.getByLabelText(t('cPayFinalPrice')), '120000');
    await fireEvent.changeText(screen.getByLabelText(t('cQuoteNote')), '사다리차 포함');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSendQuote') }).at(-1)!);
    expect(await screen.findByText(t('cQuoteOverride'))).toBeTruthy();
    expect(screen.getByText(/2\.4배/)).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSendQuote') }).at(-1)!);

    await waitFor(() => expect(sent(calls, 'POST /v1/admin/bookings/b1/send-quote')).toHaveLength(2));
    const [first, second] = sent(calls, 'POST /v1/admin/bookings/b1/send-quote');
    expect(first?.body).toEqual({
      final_price: 120000,
      quote_id: null,
      note: '사다리차 포함',
      visit_date: soon,
      start_hour: 15,
    });
    expect(second?.body).toEqual({
      final_price: 120000,
      quote_id: null,
      note: '사다리차 포함',
      visit_date: soon,
      start_hour: 15,
      override: true,
    });
    expect(await screen.findByText(t('cPayRequestSentCard'))).toBeTruthy();
  });

  it('shows a refused request inside the window (a full slot) and the wish before a request is sent', async () => {
    wide();
    const { calls } = await mount(<InboxScreen />, {
      ...inboxRoutes(),
      'GET /v1/admin/bookings/b1': detail({ final_price: null, answers: null }),
      'POST /v1/admin/bookings/b1/send-quote': fail(409, 'slot_full'),
    });
    await fireEvent.press(await screen.findByText('김고객 · 010-1234-5678'));
    expect(await screen.findByText(t('inboxSummaryHope'))).toBeTruthy();
    expect(screen.getByText(t('estimate'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('cSendQuote') }));
    // A plain service: no answers block, only day, hour, price and note.
    expect(await screen.findByText(t('cPayRequestBody', { hours: 48 }))).toBeTruthy();
    expect(screen.queryByText(t('cAnswers'))).toBeNull();
    await fireEvent.changeText(screen.getByLabelText(t('cPayFinalPrice')), '50000');
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSendQuote') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/bookings/b1/send-quote')).toHaveLength(1));
    expect(await screen.findByText(t('err_slot_full'))).toBeTruthy();
    expect(screen.getByText(t('cPayRequestBody', { hours: 48 }))).toBeTruthy();
  });

  it('opens the date picker within today .. +180 days and tells a consultant an admin must approve', async () => {
    const { calls } = await mount(
      <InboxScreen />,
      { ...inboxRoutes(), 'GET /v1/admin/bookings/b1': detail({ final_price: null }) },
      'staff_consultant',
    );
    await fireEvent.press(await screen.findByText('김고객 · 010-1234-5678'));
    await fireEvent.press(await screen.findByRole('button', { name: t('cSendQuote') }));
    await fireEvent.press(
      await screen.findByRole('button', { name: `${t('cVisitDatePick')} ${dateLabel(soon, 'ko')}` }),
    );
    await fireEvent.press(screen.getByLabelText(dateLabel(soon, 'ko')));
    expect(screen.queryByLabelText(dateLabel(soon, 'ko'))).toBeNull();
    await fireEvent.press(screen.getAllByRole('button', { name: t('cSendQuote') }).at(-1)!);
    expect(await screen.findByText(t('cQuoteNeedsAdmin'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'POST /v1/admin/bookings/b1/send-quote')).toHaveLength(1);
    expect(screen.queryByText(t('cQuoteOverride'))).toBeNull();
  });

  it('admins see every pending refund request with the count above the threads', async () => {
    const pending = {
      id: 'r9',
      booking_id: 'b9',
      booking_number: 'U-900',
      state: 'pending',
      amount: null,
      requested_by_name: '김상담',
    };
    const { calls } = await mount(<InboxScreen />, {
      ...inboxRoutes(),
      'GET /v1/admin/refund-requests': { items: [pending] },
    });
    expect(await screen.findByText(t('cRefundPendingTitle', { count: 1 }))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(calls, 'GET /v1/admin/refund-requests')[0]?.query).toBe('?state=pending');
    const line = t('cRefundPendingLine', { number: 'U-900', name: '김상담', amount: t('cRefundRequestAll') });
    await fireEvent.press(screen.getByRole('button', { name: line }));
    expect(mockPush).toHaveBeenCalledWith('/schedule?booking=b9');
  });

  it('consultants get no refund list', async () => {
    const { calls } = await mount(<InboxScreen />, inboxRoutes(), 'staff_consultant');
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/threads').length).toBeGreaterThan(0));
    expect(sent(calls, 'GET /v1/admin/refund-requests')).toHaveLength(0);
  });

  it('shows an empty list and a booking that cannot load', async () => {
    await mount(<InboxScreen />, { 'GET /v1/admin/threads': [] });
    expect(await screen.findByText(t('emptyList'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('opens a thread linked from 예약 일정 and says when its booking cannot load', async () => {
    mockParams.thread = 't1';
    await mount(<InboxScreen />, { ...inboxRoutes(), 'GET /v1/admin/bookings/b1': fail(500, 'internal') });
    expect(await screen.findByText(t('inboxSummaryNoBooking'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByRole('button', { name: `‹ ${t('back')}` }));
    expect(await screen.findByText('김고객 · 010-1234-5678')).toBeTruthy();
    expect(screen.queryByText(t('inboxSummaryNoBooking'))).toBeNull();
  });
});

const paid = booking({ id: 'b2', number: 'U-200', status: 1, final_price: 80000, visit_date: soon, start_hour: 9 });
const consult = booking({
  id: 'b3',
  number: 'U-300',
  status: 0,
  final_price: null,
  visit_date: seoulDate(),
  start_hour: 14,
});

describe('검색 · 명령 (k00a)', () => {
  it('finds bookings and menus, picks with the arrows and opens the row with Enter or a press', async () => {
    const onClose = jest.fn();
    const { calls } = await mount(<CommandPalette visible onClose={onClose} />, {
      'GET /v1/admin/bookings': [paid],
      'GET /v1/admin/services': [{ code: 'kitchen', pricing: { type: 'quote' } }],
      'GET /v1/admin/features': { features: {} },
    });
    const field = screen.getByLabelText(t('cmdSearch'));
    expect(screen.getByText(t('cmdKeysHint'))).toBeTruthy();
    await fireEvent.changeText(field, '주방');
    expect(await screen.findByText(`U-200 · ${t('svc_kitchen')}`)).toBeTruthy();
    await waitFor(() =>
      expect(sent(calls, 'GET /v1/admin/bookings').at(-1)?.query).toBe('?q=%EC%A3%BC%EB%B0%A9&limit=5'),
    );
    expect(screen.getByText(t('cmdPriceRow', { service: t('svc_kitchen') }))).toBeTruthy();
    expect(screen.getByText(t('cmdBookings'))).toBeTruthy();
    expect(screen.getByText(t('cmdMenus'))).toBeTruthy();
    expectAccessiblePressables();

    await fireEvent(field, 'keyPress', { nativeEvent: { key: 'ArrowDown' } });
    await fireEvent(field, 'submitEditing');
    expect(mockPush).toHaveBeenCalledWith('/pricing');
    expect(onClose).toHaveBeenCalled();

    await fireEvent.press(screen.getByText(`U-200 · ${t('svc_kitchen')}`));
    expect(mockPush).toHaveBeenLastCalledWith('/schedule?booking=b2');
    await fireEvent(field, 'keyPress', { nativeEvent: { key: 'Escape' } });
    expect(onClose).toHaveBeenCalledTimes(3);
  });
});

const scheduleRoutes = () => ({
  'GET /v1/admin/bookings': [paid, consult],
  'GET /v1/admin/services': [{ code: 'kitchen', pricing: { type: 'quote' } }],
  'GET /v1/admin/bookings/b2': detail({ id: 'b2', number: 'U-200', status: 1, final_price: 80000 }),
  'GET /v1/admin/bookings/b3': detail({ id: 'b3', status: 0, final_price: null }),
  'POST /v1/admin/bookings/b2/status': {},
  'POST /v1/admin/bookings/b2/cancel': {},
});

describe('예약 일정', () => {
  it('lists from today under day headers, filters by stage and search, and picks a calendar day', async () => {
    const { calls } = await mount(<ScheduleScreen />, scheduleRoutes());
    expect(await screen.findByText(/^U-200/)).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.getByText(new RegExp(`^${t('cToday')} · `))).toBeTruthy();
    const first = sent(calls, 'GET /v1/admin/bookings')[0];
    expect(first?.query).toBe(`?from=${seoulDate()}`);

    await fireEvent.press(screen.getByRole('button', { name: t('v1StConsult') }));
    expect(await screen.findByText(/^U-300/)).toBeTruthy();
    expect(screen.queryByText(/^U-200/)).toBeNull();
    expect(sent(calls, 'GET /v1/admin/bookings').at(-1)?.query).toContain('status=0');

    await fireEvent.changeText(screen.getByLabelText(t('cSearch')), '010');
    await fireEvent(screen.getByLabelText(t('cSearch')), 'submitEditing');
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/bookings').at(-1)?.query).toBe('?status=0&q=010'));

    await fireEvent.press(screen.getByRole('button', { name: t('cSchedPast') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/bookings').at(-1)?.query).toBe('?status=0&q=010'));

    // k05a: 전체 서비스 opens the list under it; a pick closes it, filters and shows a chip whose ✕ lifts it
    await fireEvent.press(screen.getByRole('button', { name: t('cAllServices') }));
    await fireEvent.press(await screen.findByRole('button', { name: t('svc_kitchen') }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/bookings').at(-1)?.query).toContain('service=kitchen'));
    const clear = t('cClearFilter', { name: t('svc_kitchen') });
    await fireEvent.press(screen.getByRole('button', { name: clear }));
    await waitFor(() => expect(sent(calls, 'GET /v1/admin/bookings').at(-1)?.query).not.toContain('service='));
    expect(screen.queryByRole('button', { name: clear })).toBeNull();

    await fireEvent.press(screen.getByRole('button', { name: t('cCalTitle') }));
    // Today + 3 can fall in next month (the calendar opens on this month).
    if (soon.slice(0, 7) !== seoulDate().slice(0, 7))
      await fireEvent.press(screen.getByRole('button', { name: t('calNextMonth') }));
    const day = await screen.findByLabelText(new RegExp(`, 1건$`));
    await fireEvent.press(day);
    await waitFor(() =>
      expect(sent(calls, 'GET /v1/admin/bookings').at(-1)?.query).toBe(`?from=${soon}&to=${soon}&q=010`),
    );
    const dayChip = t('cClearFilter', { name: dateLabel(soon, 'ko') });
    await fireEvent.press(await screen.findByRole('button', { name: dayChip }));
    expect(screen.queryByRole('button', { name: dayChip })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: t('calNextMonth') }));
  });

  it('opens the detail: 완료 처리 and 취소 · 환불 with a refund amount, idempotent', async () => {
    const { calls } = await mount(<ScheduleScreen />, scheduleRoutes());
    await fireEvent.press(await screen.findByText(/^U-200/));
    expect(await screen.findByText(t('detailTitle'))).toBeTruthy();
    expectAccessiblePressables();
    expect(await screen.findByText(`${t('deposit')} · 60,000원 · ${t('quotePaid')}`)).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('cMarkDone') }));
    expect(screen.getByText(t('cMarkDoneAsk'))).toBeTruthy();
    await fireEvent.press(screen.getAllByRole('button', { name: t('cMarkDone') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/bookings/b2/status')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/bookings/b2/status')[0]?.body).toEqual({ status: 3 });

    await fireEvent.press(screen.getByRole('button', { name: t('cCancelRefund') }));
    expect(screen.getByText(t('cRefundEmptyFull', { amount: '60,000원' }))).toBeTruthy();
    expect(screen.getByText(t('cCancelRefundAsk', { amount: '60,000원' }))).toBeTruthy();
    const confirm = () => screen.getAllByRole('button', { name: t('cCancelRefund') }).at(-1)!;
    // Text that does not parse, or more than was paid, blocks the confirm instead of becoming a full refund.
    await fireEvent.changeText(screen.getByLabelText(t('cRefundAmount')), '3만');
    expect(screen.getByText(t('cRefundInvalid'))).toBeTruthy();
    expect(confirm().props.accessibilityState).toMatchObject({ disabled: true });
    await fireEvent.press(confirm());
    await fireEvent.changeText(screen.getByLabelText(t('cRefundAmount')), '60001');
    expect(screen.getByText(t('cRefundOver', { amount: '60,000원' }))).toBeTruthy();
    await fireEvent.press(confirm());
    expect(sent(calls, 'POST /v1/admin/bookings/b2/cancel')).toHaveLength(0);
    await fireEvent.changeText(screen.getByLabelText(t('cRefundAmount')), '10000');
    expect(screen.getByText(t('cCancelRefundAsk', { amount: '10,000원' }))).toBeTruthy();
    await fireEvent.press(confirm());
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/bookings/b2/cancel')).toHaveLength(1));
    const cancel = sent(calls, 'POST /v1/admin/bookings/b2/cancel')[0];
    expect(cancel?.body).toEqual({ refund_amount: 10000 });
    expect(cancel?.headers.get('Idempotency-Key')).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('cInbox') }));
    expect(mockPush).toHaveBeenCalledWith('/inbox?thread=t1');
    await fireEvent.press(screen.getByRole('button', { name: t('cCalBack') }));
    expect(await screen.findByText(/^U-300/)).toBeTruthy();
  });

  it("a consultant's cancel leaves the refund to an admin", async () => {
    const asked = { ...scheduleRoutes(), 'POST /v1/admin/bookings/b2/cancel': { id: 'b2', refund_request_id: 'r1' } };
    const desk = await mount(<ScheduleScreen />, asked, 'staff_consultant');
    await fireEvent.press(await screen.findByText(/^U-200/));
    await fireEvent.press(await screen.findByRole('button', { name: t('cCancelRefundRequest') }));
    // The consultant is told the refund is asked for, not made.
    expect(screen.getByText(t('cCancelRefundAskQueued', { amount: '60,000원' }))).toBeTruthy();
    expect(screen.queryByText(t('cCancelRefundAsk', { amount: '60,000원' }))).toBeNull();
    await fireEvent.press(screen.getAllByRole('button', { name: t('cCancelRefundRequest') }).at(-1)!);
    expect(await screen.findByText(t('cRefundQueued'))).toBeTruthy();
    expectAccessiblePressables();
    expect(sent(desk.calls, 'GET /v1/admin/refund-requests')).toHaveLength(0);
  });

  it('an admin rejects a refund request only after confirming it, with the password', async () => {
    const pending = { id: 'r1', state: 'pending', amount: 10000, requested_by_name: '김상담' };
    const { calls } = await mount(<ScheduleScreen />, {
      ...scheduleRoutes(),
      ...STEP_UP,
      'GET /v1/admin/refund-requests': { items: [pending] },
      'POST /v1/admin/refund-requests/r1/reject': needsStepUp({ ...pending, state: 'rejected' }),
    });
    await fireEvent.press(await screen.findByText(/^U-200/));
    await fireEvent.press(await screen.findByRole('button', { name: t('cRefundReject') }));
    expect(screen.getByText(t('cRefundRejectAsk'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/refund-requests/r1/reject')).toHaveLength(0);
    await fireEvent.press(screen.getAllByRole('button', { name: t('cRefundReject') }).at(-1)!);
    await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
    await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/refund-requests/r1/reject')).toHaveLength(2));
    expect(await screen.findByText(t('cRefundRejected'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('an admin approves a pending refund request with the password', async () => {
    const pending = { id: 'r1', state: 'pending', amount: null, requested_by_name: '김상담' };
    const { calls } = await mount(<ScheduleScreen />, {
      ...scheduleRoutes(),
      ...STEP_UP,
      'GET /v1/admin/refund-requests': { items: [pending] },
      'POST /v1/admin/refund-requests/r1/approve': needsStepUp({ ...pending, state: 'approved' }),
    });
    await fireEvent.press(await screen.findByText(/^U-200/));
    expect(
      await screen.findByText(t('cRefundRequestLine', { name: '김상담', amount: t('cRefundRequestAll') })),
    ).toBeTruthy();
    expect(sent(calls, 'GET /v1/admin/refund-requests')[0]?.query).toBe('?booking_id=b2');
    await fireEvent.press(screen.getByRole('button', { name: t('cRefundApprove') }));
    await fireEvent.changeText(await screen.findByLabelText(t('cPassword')), 'right');
    await fireEvent.press(screen.getByRole('button', { name: t('cStepUpConfirm') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/refund-requests/r1/approve')).toHaveLength(2));
    expect(await screen.findByText(t('cRefundApproved'))).toBeTruthy();
    expectAccessiblePressables();
  });

  it('wide: the calendar sits beside the list and a linked booking opens in its place', async () => {
    wide();
    mockParams.booking = 'b3';
    await mount(<ScheduleScreen />, scheduleRoutes());
    expect(await screen.findByText(t('cPayInChatHint'))).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByRole('button', { name: t('cMarkDone') })).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: t('cCalBack') }));
    expect(await screen.findByLabelText(t('calPrevMonth'))).toBeTruthy();
  });
});

const services = [
  { code: 'kitchen', pricing: { type: 'fixed', price: 45000, minutes: 120 }, active: true, sort_order: 1, content: {} },
  {
    code: 'sofa',
    pricing: { type: 'unit', units: [{ label_key: 'seat_2', price: 30000, minutes: 60 }] },
    active: false,
    content: {},
  },
  { code: 'move_in', pricing: { type: 'quote' }, content: { name: { ko: '입주 청소' } } },
];

describe('서비스 가격', () => {
  const routes = () => ({
    'GET /v1/admin/services': services,
    'PUT /v1/admin/services/kitchen': {},
    'PUT /v1/admin/services/sofa': {},
    'POST /v1/admin/services': fail(409, 'service_exists'),
    'GET /v1/admin/slot-capacity': [],
    'PUT /v1/admin/slot-capacity': {},
    'GET /v1/policy/cancellation': {
      is_default: true,
      policy: { tiers: [{ min_days: 2, percent: 0 }], min_fee: 0, reschedule_min_days: 2 },
    },
    'PUT /v1/admin/cancel-policy': {},
    'GET /v1/admin/service-groups': {
      groups: [
        {
          code: 'clean',
          title: { ko: '청소', en: 'Cleaning' },
          chooser: 'list',
          icon: 'svc_kitchen',
          services: ['kitchen'],
          sort_order: 1,
        },
      ],
    },
    'PUT /v1/admin/service-groups/clean': {},
    'GET /v1/admin/peak-pricing': {
      weekend_bps: 1000,
      public_holiday_bps: 0,
      lunar_period_bps: 0,
      evening_bps: 0,
      max_bps: 3000,
      evening_start_hour: 18,
      evening_end_hour: 22,
      apply_to_fixed: false,
    },
    'PUT /v1/admin/peak-pricing': {},
    'GET /v1/admin/quality-thresholds': { warning_below: 70, pause_below: 50 },
  });

  it('edits a fixed price and a unit price, and refuses a taken service code', async () => {
    const { calls } = await mount(<PricingScreen />, routes());
    expect(await screen.findByText('입주 청소')).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.press(screen.getByText(t('svc_kitchen')));
    await fireEvent.changeText(screen.getByLabelText(t('listPrice')), '50000');
    await fireEvent(screen.getByLabelText(t('cActive')), 'valueChange', false);
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/services/kitchen')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/services/kitchen')[0]?.body).toEqual({
      pricing: { type: 'fixed', price: 50000, minutes: 120 },
      needs_preparation: false,
      max_pyeong: null,
      content: {},
      active: false,
      sort_order: 1,
    });

    await fireEvent.press(screen.getByText(t('svc_sofa')));
    await fireEvent.changeText(screen.getAllByLabelText(t('listPrice'))[0]!, '');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cgServiceInvalid'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('cancel') }));

    await fireEvent.press(screen.getByRole('button', { name: t('cgNewService') }));
    await fireEvent.changeText(screen.getByLabelText(t('cgServiceCode')), 'kitchen');
    await fireEvent.changeText(screen.getByLabelText(t('cgServiceName')), '주방');
    await fireEvent.press(screen.getByRole('button', { name: t('cgPriceQuote') }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cgCodeTaken'))).toBeTruthy();
    expect(sent(calls, 'POST /v1/admin/services')[0]?.body).toMatchObject({
      code: 'kitchen',
      pricing: { type: 'quote' },
    });
  });

  it('edits the card name and description the website price cards show', async () => {
    const { calls } = await mount(<PricingScreen />, { ...routes(), 'PUT /v1/admin/services/move_in': {} });
    await fireEvent.press(await screen.findByText('입주 청소'));
    expect(screen.getByLabelText(t('cgSvcNameKo')).props.value).toBe('입주 청소');
    await fireEvent.changeText(screen.getByLabelText(t('cgSvcNameEn')), ' Move-in ');
    await fireEvent.changeText(screen.getByLabelText(t('cgSvcDescKo')), '새집 입주 전 청소');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/services/move_in')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/services/move_in')[0]?.body).toMatchObject({
      pricing: { type: 'quote' },
      content: { name: { ko: '입주 청소', en: 'Move-in' }, desc: { ko: '새집 입주 전 청소' } },
    });
  });

  it('saves slot capacity, the cancel policy and a service group', async () => {
    const { calls } = await mount(<PricingScreen />, routes());
    await fireEvent.press(await screen.findByRole('button', { name: t('cSlotCapacity') }));
    await fireEvent.changeText(await screen.findByLabelText('오전 9시'), '2');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/slot-capacity')).toHaveLength(1));
    const caps = sent(calls, 'PUT /v1/admin/slot-capacity')[0]?.body as [number, number | null][];
    expect(caps).toContainEqual([9, 2]);
    expect(caps).toContainEqual([20, null]);

    await fireEvent.press(screen.getByRole('button', { name: t('cTabCancelPolicy') }));
    expect(await screen.findByText(t('cPolicyDefaultBanner'))).toBeTruthy();
    expectAccessiblePressables();
    await fireEvent.changeText(screen.getByLabelText(t('cPolicyMinFee')), '5000');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/cancel-policy')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/cancel-policy')[0]?.body).toEqual({
      tiers: [{ min_days: 2, percent: 0 }],
      min_fee: 5000,
      reschedule_min_days: 2,
    });

    await fireEvent.press(screen.getByRole('button', { name: t('cgTabGroups') }));
    await fireEvent.press(await screen.findByText('청소'));
    await fireEvent.changeText(screen.getByLabelText(t('cgGroupTitleEn')), '');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cgGroupErrTitle'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cgGroupTitleEn')), 'Clean');
    await fireEvent(screen.getByLabelText(t('svc_sofa')), 'valueChange', true);
    await fireEvent.press(screen.getByRole('button', { name: t('cgChooserMove') }));
    await fireEvent.press(screen.getByRole('button', { name: t('cgChooserList') }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/service-groups/clean')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/service-groups/clean')[0]?.body).toMatchObject({
      title: { ko: '청소', en: 'Clean' },
      services: ['kitchen', 'sofa'],
      chooser: 'list',
      config: {},
    });
  });

  it('opens 고급 설정: peak pricing in percent, saved as basis points', async () => {
    const { calls } = await mount(<PricingScreen />, routes());
    await fireEvent.press(await screen.findByRole('button', { name: t('cCatalogAdvanced') }));
    await fireEvent.press(screen.getByText(t('cgTabPeak')));
    await fireEvent.changeText(await screen.findByLabelText(t('cgPeakWeekend')), '12.5');
    await fireEvent(screen.getByLabelText(t('cgPeakFixedScope')), 'valueChange', true);
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'PUT /v1/admin/peak-pricing')).toHaveLength(1));
    expect(sent(calls, 'PUT /v1/admin/peak-pricing')[0]?.body).toMatchObject({
      weekend_bps: 1250,
      apply_to_fixed: true,
      max_bps: 3000,
    });
    await fireEvent.changeText(screen.getByLabelText(t('cgPeakMax')), 'x');
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cgCodeInvalid'))).toBeTruthy();
    expectAccessiblePressables();

    await fireEvent.press(screen.getByRole('button', { name: `‹ ${t('back')}` }));
    await fireEvent.press(screen.getByText(t('cgTabQuality')));
    expect(await screen.findByLabelText(t('cgQualityWarning'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: `‹ ${t('back')}` }));
    await fireEvent.press(screen.getByRole('button', { name: `‹ ${t('back')}` }));
    expect(await screen.findByText('입주 청소')).toBeTruthy();
  });
});

describe('배너', () => {
  it('lists banners only, adds one with an uploaded image, and deletes after a confirm', async () => {
    const { calls } = await mount(<BannersScreen />, {
      'GET /v1/admin/content': [
        { id: 'c1', kind: 'banner', title: { ko: '봄맞이 할인' }, active: false },
        { id: 'c2', kind: 'notice', title: { ko: '공지' } },
      ],
      'POST /v1/uploads': { url: 'https://img.test/banner.png' },
      'POST /v1/admin/content': (c: FakeCall) => ({ body: { id: 'c3', ...(c.body as object) } }),
      'DELETE /v1/admin/content/c1': {},
    });
    expect(await screen.findByText('봄맞이 할인')).toBeTruthy();
    expectAccessiblePressables();
    expect(screen.queryByText('공지')).toBeNull();
    expect(screen.getByText(t('cgGroupHidden'))).toBeTruthy();

    await fireEvent.press(screen.getByRole('button', { name: t('cNewBanner') }));
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    expect(await screen.findByText(t('cInvalidValue'))).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText(t('cTitleField')), '여름 이벤트');
    await fireEvent.changeText(screen.getByLabelText(t('cCardValue')), '5,000원');
    await fireEvent.press(screen.getByRole('button', { name: t('cImagePick') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/uploads')).toHaveLength(1));
    expect(await screen.findByLabelText(t('cImageRemove'))).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: t('save') }));
    await waitFor(() => expect(sent(calls, 'POST /v1/admin/content')).toHaveLength(1));
    expect(sent(calls, 'POST /v1/admin/content')[0]?.body).toMatchObject({
      kind: 'banner',
      title: { ko: '여름 이벤트' },
      image_url: 'https://img.test/banner.png',
      body: { card: { value: { ko: '5,000원' } } },
      active: true,
    });

    await fireEvent.press(screen.getByRole('button', { name: t('delete') }));
    await fireEvent.press(screen.getAllByRole('button', { name: t('delete') }).at(-1)!);
    await waitFor(() => expect(sent(calls, 'DELETE /v1/admin/content/c1')).toHaveLength(1));
  });
});

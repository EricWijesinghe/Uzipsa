import { describe, expect, it } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';

import Bookings from '../app/(tabs)/bookings';
import BookingDetail from '../app/booking/[id]';
import FindBooking from '../app/find-booking';
import { booking, callsTo, setup, type Answer, type Server } from './harness';

// M6.2 customer app 3.1: the intake form, the progress timeline and the old number lookup, each behind its own switch.

const PAID = booking({ id: 'b2', status: 1, final_price: 50000, deposit: 50000, paid_amount: 50000 });
const ROUTES = { bookings: Bookings, 'booking/[id]': BookingDetail, 'find-booking': FindBooking };

const INTAKE = {
  number: 'U-1',
  editable: true,
  pipa_version: '2026-12-01',
  address: { road_address: '서울 마포구 월드컵북로 400', detail: '101호', zip_code: null },
  area_pyeong: null,
  preferred_date: '2099-01-15',
  house_state: null,
  time_slot: null,
  depositor_name: null,
  parking: null,
  request: null,
  entry_code_set: false,
  contract: { id: 7, title: '청소 서비스 계약서', image_url: null },
};

const TIMELINE = {
  steps: [
    { step: 'assigned', at: '2030-01-10T00:00:00Z' },
    { step: 'on_the_way', at: '2030-01-10T00:30:00Z' },
    { step: 'done', at: '2030-01-10T05:00:00Z' },
  ],
  photos: { before: ['https://x/v1/files/a.jpg?sig=1'], after: ['https://x/v1/files/b.jpg?sig=2'] },
};

function server(features: Record<string, boolean>, extra: Record<string, () => Answer> = {}): Server {
  return (call) => {
    const key = `${call.method} ${call.path}`;
    if (extra[key]) return extra[key]();
    switch (key) {
      case 'GET /v1/features':
        return { body: { address_search: false, card_billing: false, ...features } };
      case 'GET /v1/bookings':
        return { body: [PAID] };
      case 'GET /v1/bookings/b2':
        return { body: PAID };
      case 'GET /v1/services':
        return { body: [] };
      case 'GET /v1/bookings/b2/intake':
        return { body: INTAKE };
      case 'GET /v1/bookings/b2/timeline':
        return { body: TIMELINE };
      default:
        return undefined;
    }
  };
}

const OFF = { app_intake: false, booking_timeline: false, alias_lookup: false };
const ON = { app_intake: true, booking_timeline: true, alias_lookup: true };

describe('switches off', () => {
  it('the booking screen calls none of the new routes and the bookings tab has no old number link', async () => {
    const { calls } = await setup(ROUTES, server(OFF), '/booking/b2');
    expect(await screen.findByText('50,000원')).toBeTruthy();
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/features')).toHaveLength(1));
    expect(callsTo(calls, 'GET', '/v1/bookings/b2/intake')).toHaveLength(0);
    expect(callsTo(calls, 'GET', '/v1/bookings/b2/timeline')).toHaveLength(0);
    expect(screen.queryByText('진행 상황')).toBeNull();
    expect(screen.queryByText('기재사항')).toBeNull();
  });

  it('the bookings tab hides the old number link', async () => {
    await setup(ROUTES, server(OFF), '/bookings');
    expect(await screen.findByText('결제 완료')).toBeTruthy();
    expect(screen.queryByText('예전 예약번호로 찾기')).toBeNull();
  });
});

describe('progress timeline (booking_timeline on)', () => {
  it('lists the steps reached in Korea time and the shared photos', async () => {
    await setup(ROUTES, server({ ...OFF, booking_timeline: true }), '/booking/b2');
    expect(await screen.findByText('진행 상황')).toBeTruthy();
    expect(screen.getByText('팀 배정')).toBeTruthy();
    expect(screen.getByText('1월 10일 오전 9:00')).toBeTruthy();
    expect(screen.getByText('방문 안내')).toBeTruthy();
    expect(screen.getByText('완료')).toBeTruthy();
    expect(screen.queryByText('도착')).toBeNull();
    expect(screen.getByText('청소 전 사진')).toBeTruthy();
    expect(screen.getByText('청소 후 사진')).toBeTruthy();
  });

  it('shows nothing when the server answers 404', async () => {
    await setup(
      ROUTES,
      server(
        { ...OFF, booking_timeline: true },
        { 'GET /v1/bookings/b2/timeline': () => ({ status: 404, body: { error: { code: 'not_found' } } }) },
      ),
      '/booking/b2',
    );
    expect(await screen.findByText('50,000원')).toBeTruthy();
    expect(screen.queryByText('진행 상황')).toBeNull();
  });
});

describe('intake form (app_intake on)', () => {
  it('saves only after both consents, without a token and without a blank door code', async () => {
    const { calls } = await setup(
      ROUTES,
      server({ ...OFF, app_intake: true }, { 'POST /v1/bookings/b2/intake': () => ({ body: INTAKE }) }),
      '/booking/b2',
    );
    expect(await screen.findByText('기재사항')).toBeTruthy();
    expect(screen.getByDisplayValue('서울 마포구 월드컵북로 400')).toBeTruthy();
    // The form's button comes before the visit notes' own 저장.
    const save = () => screen.getAllByRole('button', { name: '저장' })[0]!;
    expect(save().props.accessibilityState?.disabled).toBe(true);
    await fireEvent.press(screen.getByRole('button', { name: '거주 중' }));
    await fireEvent.changeText(screen.getByLabelText('입금자명'), ' 김지은 ');
    await fireEvent.press(screen.getByRole('checkbox', { name: '개인정보 수집·이용에 동의해요 (필수)' }));
    expect(save().props.accessibilityState?.disabled).toBe(true);
    await fireEvent.press(screen.getByRole('checkbox', { name: '계약 내용을 확인했고 동의해요 (필수)' }));
    await fireEvent.press(save());
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/bookings/b2/intake')).toHaveLength(1));
    const body = callsTo(calls, 'POST', '/v1/bookings/b2/intake')[0]!.body as Record<string, unknown>;
    expect(body).toMatchObject({
      road_address: '서울 마포구 월드컵북로 400',
      detail: '101호',
      house_state: 'occupied',
      depositor_name: '김지은',
      pipa_version: '2026-12-01',
      pipa_agreed: true,
      contract_id: 7,
      contract_agreed: true,
      preferred_date: '2099-01-15',
    });
    expect(body).not.toHaveProperty('token');
    expect(body).not.toHaveProperty('entry_code');
    expect(await screen.findByText('저장했어요')).toBeTruthy();
  });

  it('reads only once the team is assigned', async () => {
    await setup(
      ROUTES,
      server(
        { ...OFF, app_intake: true },
        { 'GET /v1/bookings/b2/intake': () => ({ body: { ...INTAKE, editable: false } }) },
      ),
      '/booking/b2',
    );
    expect(await screen.findByText(/더 고칠 수 없어요/)).toBeTruthy();
    expect(screen.queryByText('개인정보 수집·이용 안내')).toBeNull();
  });
});

describe('old number lookup (alias_lookup on)', () => {
  it('opens from the bookings tab, finds the booking, and shows one message for every miss', async () => {
    let found = false;
    const { calls } = await setup(
      ROUTES,
      server(ON, {
        'POST /v1/bookings/alias-lookup': () =>
          found
            ? {
                body: {
                  number: 'U-9',
                  old_number: 'BR-1',
                  source: 'brain',
                  service_code: 'kitchen',
                  visit_date: '2025-05-01',
                  start_hour: 9,
                  status: 3,
                  road_address: '서울 마포구 월드컵북로 400',
                },
              }
            : { status: 404, body: { error: { code: 'not_found' } } },
      }),
      '/bookings',
    );
    await fireEvent.press(await screen.findByText('예전 예약번호로 찾기'));
    expect(await screen.findByText('예전 예약 찾기')).toBeTruthy();
    await fireEvent.changeText(screen.getByLabelText('예전 예약번호'), ' BR-1 ');
    await fireEvent.changeText(screen.getByLabelText('휴대폰 번호'), '010-1234-5678');
    await fireEvent.press(screen.getByRole('button', { name: '찾기' }));
    expect(await screen.findByText('맞는 예약이 없어요. 번호를 확인해 주세요.')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/bookings/alias-lookup')[0]?.body).toEqual({
      number: 'BR-1',
      phone: '010-1234-5678',
    });
    found = true;
    await fireEvent.press(screen.getByRole('button', { name: '찾기' }));
    expect(await screen.findByText('U-9')).toBeTruthy();
    expect(screen.getByText('2025-05-01')).toBeTruthy();
    expect(screen.queryByText('맞는 예약이 없어요. 번호를 확인해 주세요.')).toBeNull();
  });
});

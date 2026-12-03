import { describe, expect, it } from '@jest/globals';
import { fireEvent, screen, waitFor } from '@testing-library/react-native';
import { Text } from 'react-native';

import AddressPick from '../app/book/address';
import Done from '../app/book/done';
import Prep from '../app/book/prep';
import Schedule from '../app/book/schedule';
import MoveChooser from '../app/move';
import QuoteFlow from '../app/quote/[code]';
import RequestStatus from '../app/request/[id]';
import ServiceScreen from '../app/service/[code]';
import SignIn from '../app/sign-in';
import { firstWishDay } from '../src/flow';
import { booking, callsTo, json, setup, type Server } from './harness';

const SERVICES = [
  { code: 'kitchen', pricing: { type: 'fixed', price: 45000, minutes: 120 } },
  { code: 'studio', pricing: { type: 'fixed', price: 59000, minutes: 180 }, needs_preparation: true, max_pyeong: 10 },
  { code: 'move_in', pricing: { type: 'quote' } },
];
const ADDRESS = {
  id: 'a1',
  kind: 'home',
  label: '우리집',
  road_address: '서울 마포구 월드컵북로 400',
  detail: '101호',
  district_code: '11440',
  size_pyeong: 8,
};
const BIG = { ...ADDRESS, id: 'a2', label: '사무실', size_pyeong: 30 };

const ROUTES = {
  index: () => <Text>HOME</Text>,
  'service/[code]': ServiceScreen,
  'book/address': AddressPick,
  'book/schedule': Schedule,
  'book/prep': Prep,
  'book/done': Done,
  'request/[id]': RequestStatus,
  move: MoveChooser,
  'quote/[code]': QuoteFlow,
  'sign-in': SignIn,
  'booking/[id]': () => <Text>BOOKING</Text>,
};

function server(
  opts: {
    addresses?: unknown[];
    consult?: { status: number; body: unknown };
    name?: string | null;
    consultFirst?: boolean;
    /** Pay-now discounts (switch pay_now_discounts): coupons, wallet, the server price per coupon, the checkout answer. */
    discounts?: {
      coupons?: unknown[];
      wallet?: unknown;
      price?: (couponId: unknown) => number;
      intent?: (body: Record<string, unknown>) => Record<string, unknown>;
    };
  } = {},
) {
  const created = booking({ id: 'b9', visit_date: firstWishDay(), start_hour: 9 });
  const route: Server = (call) => {
    switch (`${call.method} ${call.path}`) {
      case 'GET /v1/config':
        return { body: { booking: { consult_first: opts.consultFirst ?? true } } };
      case 'GET /v1/services':
        return { body: SERVICES };
      case 'GET /v1/payments/methods':
        return { body: [{ code: 'card', flow: 'checkout', gateway: 'tosspayments' }] };
      case 'GET /v1/features':
        return {
          body: { address_search: false, card_billing: false, pay_now_discounts: opts.discounts !== undefined },
        };
      case 'GET /v1/me/coupons':
        return { body: opts.discounts?.coupons ?? [] };
      case 'GET /v1/me/points':
        return opts.discounts?.wallet ? { body: opts.discounts.wallet } : { status: 500, body: {} };
      case 'POST /v1/bookings/price': {
        const total = opts.discounts?.price?.(json(call).coupon_id) ?? 45000;
        return {
          body: {
            list_price: 45000,
            peak_surcharge: 0,
            multi_discount: 0,
            discount: 45000 - total,
            welcome: false,
            total,
          },
        };
      }
      case 'POST /v1/checkouts':
        if (opts.discounts?.intent) return { body: opts.discounts.intent(json(call)) };
        return {
          body: {
            id: 'ck1',
            amount: 45000,
            total: 45000,
            points: 0,
            order_name: '주방 청소',
            method: 'card',
            gateway: 'tosspayments',
            channel_key: '',
          },
        };
      case 'GET /v1/me/addresses':
        return { body: opts.addresses ?? [ADDRESS, BIG] };
      case 'GET /v1/me':
        return { body: { name: opts.name === undefined ? '김고객' : opts.name, phone: '01012345678', created_at: '' } };
      case 'GET /v1/slots':
        return {
          body: [
            { start_hour: 9, available: true },
            { start_hour: 13, available: false },
            { start_hour: 14, available: true, seats_left: 1 },
          ],
        };
      case 'POST /v1/quote/estimate':
        return { body: { total: 350000 } };
      case 'POST /v1/bookings':
        return opts.consult ?? { body: opts.discounts ? { ...created, status: 1 } : created };
      case 'GET /v1/bookings/b9':
        return { body: created };
      default:
        return undefined;
    }
  };
  return route;
}

const lastButton = (name: string) => screen.getAllByRole('button', { name }).at(-1)!;

/** 희망 시간 [변경] (c09) → a start-hour chip → its 선택 button (c09b). */
async function pickHour(chip = '9시', confirm = '오전 9시 선택') {
  const changes = await screen.findAllByRole('button', { name: '변경' });
  await fireEvent.press(changes.at(-1)!);
  await fireEvent.press(await screen.findByRole('button', { name: chip }));
  await fireEvent.press(screen.getByRole('button', { name: confirm }));
}

describe('pay now (consult_first turned off by the owner)', () => {
  it('goes service → address → day and hour → the final price → Toss, with no consultation step', async () => {
    const { calls, pending } = await setup(ROUTES, server({ consultFirst: false }), '/service/kitchen');
    expect(await screen.findByText('부가세 포함')).toBeTruthy();
    expect(screen.queryByText(/추가 금액/)).toBeNull();
    await fireEvent.press(await screen.findByRole('button', { name: '예약하기' }));
    await fireEvent.press(await screen.findByRole('radio', { name: /^우리집, .* · 8평$/ }));
    await fireEvent.press(screen.getByRole('button', { name: '다음' }));
    await pickHour();
    expect(screen.queryByText(/상담/)).toBeNull();
    await fireEvent.press(lastButton('다음'));

    expect(await screen.findByText('45,000원 결제하기')).toBeTruthy();
    expect(screen.queryByText(/추가 금액/)).toBeNull();
    expect(screen.queryByText('상담을 신청할까요?')).toBeNull();
    expect(callsTo(calls, 'POST', '/v1/checkouts')[0]?.body).toMatchObject({
      kind: 'booking',
      method: 'card',
      booking: { service_code: 'kitchen', address_id: 'a1', visit_date: firstWishDay(), start_hour: 9 },
    });
    await fireEvent.press(lastButton('결제하기'));
    await waitFor(async () => expect(await pending.get('customer.pay.pending')).toContain('ck1'));
    expect(callsTo(calls, 'POST', '/v1/bookings')).toHaveLength(0);
  });
});

describe('pay now with coupons and points (switch pay_now_discounts on)', () => {
  const COUPON = (amount: number) => ({ id: 'k1', name: '봄맞이 쿠폰', amount, expires_at: '2099-01-01T00:00:00Z' });
  const echo = (body: Record<string, unknown>) => {
    const total = body.expected_total as number;
    const points = (body.points as number | undefined) ?? 0;
    return {
      id: 'ck1',
      amount: total - points,
      total,
      points,
      order_name: '청소 예약',
      method: 'card',
      gateway: 'tosspayments',
      channel_key: '',
    };
  };
  const toPayStep = async () => {
    await fireEvent.press(await screen.findByRole('button', { name: '예약하기' }));
    await fireEvent.press(await screen.findByRole('radio', { name: /^우리집, .* · 8평$/ }));
    await fireEvent.press(screen.getByRole('button', { name: '다음' }));
    await pickHour();
    await fireEvent.press(lastButton('다음'));
  };

  it('puts the picked coupon on the server price and opens Toss for that final amount', async () => {
    const discounts = { coupons: [COUPON(5000)], price: (k: unknown) => (k === 'k1' ? 40000 : 45000), intent: echo };
    const { calls, pending } = await setup(ROUTES, server({ consultFirst: false, discounts }), '/service/kitchen');
    await toPayStep();
    await fireEvent.press(await screen.findByText('−5,000원'));
    expect(callsTo(calls, 'POST', '/v1/bookings/price').map((c) => json(c).coupon_id)).toEqual([null, 'k1']);
    await fireEvent.press(await screen.findByRole('button', { name: '40,000원 결제하기' }));
    await waitFor(async () => expect(await pending.get('customer.pay.pending')).toContain('ck1'));
    expect(json(callsTo(calls, 'POST', '/v1/checkouts')[0]!)).toMatchObject({
      kind: 'booking',
      expected_total: 40000,
      booking: { coupon_id: 'k1', consult: false },
    });
    expect(json(callsTo(calls, 'POST', '/v1/checkouts')[0]!).points).toBeUndefined();
  });

  it('caps the points at the programme limit and charges the rest', async () => {
    const discounts = { wallet: { enabled: true, balance: 100000, max_use_bps: 1000 }, intent: echo };
    const { calls, pending } = await setup(ROUTES, server({ consultFirst: false, discounts }), '/service/kitchen');
    await toPayStep();
    await fireEvent.changeText(await screen.findByLabelText('포인트 사용'), '99999');
    expect(await screen.findByRole('button', { name: '40,500원 결제하기' })).toBeTruthy();
    await fireEvent.press(lastButton('40,500원 결제하기'));
    await waitFor(async () => expect(await pending.get('customer.pay.pending')).toContain('ck1'));
    expect(json(callsTo(calls, 'POST', '/v1/checkouts')[0]!)).toMatchObject({ expected_total: 45000, points: 4500 });
  });

  it('books a booking the coupon covers in full with no payment method and no Toss page', async () => {
    const discounts = { coupons: [COUPON(50000)], price: (k: unknown) => (k === 'k1' ? 0 : 45000) };
    const { calls, pending } = await setup(ROUTES, server({ consultFirst: false, discounts }), '/service/kitchen');
    await toPayStep();
    await fireEvent.press(await screen.findByText('−45,000원'));
    await fireEvent.press(await screen.findByRole('button', { name: '결제하기' }));
    expect(await screen.findByText('BOOKING')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/bookings')[0]?.body).toMatchObject({
      coupon_id: 'k1',
      expected_total: 0,
      consult: false,
    });
    expect(json(callsTo(calls, 'POST', '/v1/bookings')[0]!).payment_method_id).toBeUndefined();
    expect(callsTo(calls, 'POST', '/v1/checkouts')).toHaveLength(0);
    expect(await pending.get('customer.pay.pending')).toBeFalsy();
  });

  it('refuses a checkout whose server price is not the price shown, before any Toss page', async () => {
    const discounts = { intent: (b: Record<string, unknown>) => ({ ...echo(b), total: 46000, amount: 46000 }) };
    const { calls, pending } = await setup(ROUTES, server({ consultFirst: false, discounts }), '/service/kitchen');
    await toPayStep();
    await fireEvent.press(await screen.findByRole('button', { name: '45,000원 결제하기' }));
    expect(await screen.findByText('가격이 바뀌었어요. 새 견적을 확인하고 다시 시도해 주세요.')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/checkouts')).toHaveLength(1);
    expect(await pending.get('customer.pay.pending')).toBeFalsy();
  });
});

describe('consultation request', () => {
  it('goes service → address → wished day and hour → ask → done, without payment', async () => {
    const { calls } = await setup(ROUTES, server(), '/service/kitchen');
    await fireEvent.press(await screen.findByRole('button', { name: '상담 신청' }));

    expect(await screen.findByText('방문할 주소를 골라 주세요')).toBeTruthy();
    expect(screen.getByRole('button', { name: '다음', disabled: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('radio', { name: /^우리집, .* · 8평$/ }));
    await fireEvent.press(screen.getByRole('button', { name: '다음' }));

    expect(await screen.findByText('희망하는 날짜와 시간을 골라 주세요')).toBeTruthy();
    expect(screen.getByText('실제 방문 일정은 상담 후 확정돼요.')).toBeTruthy();
    expect(screen.getByText('약 2시간')).toBeTruthy();
    expect(screen.getByText('시간을 골라 주세요')).toBeTruthy();
    expect(lastButton('다음').props.accessibilityState).toMatchObject({ disabled: true });
    await fireEvent.press(screen.getAllByRole('button', { name: '변경' }).at(-1)!);
    // A full hour (13시) is not offered; the latest start is named for the 2-hour service.
    expect(await screen.findByRole('button', { name: '2시' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: '1시' })).toBeNull();
    expect(screen.getByText('서비스가 약 2시간이라 오후 2시까지 시작할 수 있어요.')).toBeTruthy();
    expect(screen.getByRole('button', { name: '선택', disabled: true })).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '9시' }));
    await fireEvent.press(screen.getByRole('button', { name: '오전 9시 선택' }));
    expect(await screen.findByText('오전 9시~10시')).toBeTruthy();
    await fireEvent.press(lastButton('다음'));

    expect(await screen.findByText('상담을 신청할까요?')).toBeTruthy();
    expect(screen.getByText(/결제는 그 다음에 진행돼요/)).toBeTruthy();
    await fireEvent.press(lastButton('상담 신청'));

    expect(await screen.findByText('상담 요청이 접수됐어요')).toBeTruthy();
    const post = callsTo(calls, 'POST', '/v1/bookings')[0];
    expect(post?.body).toEqual({
      service_code: 'kitchen',
      unit_index: null,
      address_id: 'a1',
      visit_date: firstWishDay(),
      start_hour: 9,
      coupon_id: null,
      consult: true,
    });
    expect(post?.headers.get('Idempotency-Key')).toBeTruthy();
    expect(callsTo(calls, 'GET', '/v1/slots')[0]?.query).toContain('quote=false');
    expect(await screen.findByText('서울 마포구 월드컵북로 400')).toBeTruthy();
    expect(screen.getByText('희망 일시')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '예약 보기' }));
    expect(await screen.findByText('상담팀이 견적을 준비하고 있어요')).toBeTruthy();
  });

  it('skips the address step for one fitting home, shows the tools, and reports a refused request', async () => {
    await setup(
      ROUTES,
      server({
        addresses: [ADDRESS],
        consult: { status: 409, body: { error: { code: 'too_many_open_requests' } } },
      }),
      '/service/studio',
    );
    await fireEvent.press(await screen.findByRole('button', { name: '상담 신청' }));
    await pickHour();
    await fireEvent.press(lastButton('다음'));
    expect(await screen.findByText('청소기')).toBeTruthy();
    expect(await screen.findByText(/김고객님/)).toBeTruthy();
    await fireEvent.press(lastButton('다음'));
    await fireEvent.press(lastButton('상담 신청'));
    expect(await screen.findByText(/진행 중인 요청이 너무 많아요/)).toBeTruthy();
  });

  it('keeps a home over the size limit out of a studio request', async () => {
    await setup(ROUTES, server(), '/service/studio');
    await fireEvent.press(await screen.findByRole('button', { name: '상담 신청' }));
    expect(await screen.findByText('상담으로 안내해 드릴게요.')).toBeTruthy();
    await fireEvent.press(screen.getByRole('radio', { name: /^사무실, .* · 30평$/ }));
    expect(await screen.findByText('원룸 청소는 10평 이하만 가능해요.')).toBeTruthy();
    expect(screen.getByRole('button', { name: '다음', disabled: true })).toBeTruthy();
  });

  it('asks a nameless account for its name before sending', async () => {
    const { calls } = await setup(ROUTES, server({ addresses: [ADDRESS], name: null }), '/service/kitchen');
    await fireEvent.press(await screen.findByRole('button', { name: '상담 신청' }));
    await pickHour();
    await fireEvent.press(lastButton('다음'));
    await fireEvent.press(lastButton('상담 신청'));
    expect(await screen.findByLabelText('이름')).toBeTruthy();
    expect(callsTo(calls, 'POST', '/v1/bookings')).toHaveLength(0);
  });
});

describe('quote questions', () => {
  it('opens the questions from the detail, shows the estimate with the answers, then requests with them', async () => {
    const { calls } = await setup(ROUTES, server({ addresses: [ADDRESS] }), '/service/move_in');
    expect(await screen.findByText('질문에 답하면 바로 알려 드려요')).toBeTruthy(); // c07m
    expect(screen.getByText('질문 3단계에 답하기')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '예상 금액 알아보기' }));

    expect(await screen.findByText('어떤 청소가 필요하세요?')).toBeTruthy();
    expect(screen.getByText('1 / 3')).toBeTruthy();
    expect(screen.getByRole('button', { name: '다음', disabled: true })).toBeTruthy();
    expect(screen.getByRole('radio', { name: '짐 없음' }).props.accessibilityState).toMatchObject({ checked: true });
    await fireEvent.press(screen.getByText('일반 입주'));
    await fireEvent.press(screen.getByRole('button', { name: '다음' }));

    expect(await screen.findByText('집 구조를 알려주세요')).toBeTruthy();
    expect(screen.queryByText('건물 유형')).toBeNull(); // not one of the seven questions (c07m3)
    expect(screen.getByText('1.5룸')).toBeTruthy();
    await fireEvent.press(screen.getByText('방 2개'));
    await fireEvent.press(screen.getByRole('button', { name: '아니요' }));
    await fireEvent.press(screen.getByRole('button', { name: '다음' }));

    expect(await screen.findByText('공간을 알려주세요')).toBeTruthy();
    expect(screen.getByText('3 / 3')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '없음' }));
    expect(await screen.findByText('몇 층인가요?')).toBeTruthy();
    await fireEvent.press(screen.getByText('3층 이상'));
    await fireEvent.press(screen.getAllByRole('button', { name: '2' })[0]!);
    await fireEvent.press(screen.getByRole('button', { name: '예상 금액 보기' }));

    expect(await screen.findByText('예상 견적이에요')).toBeTruthy(); // c07m4
    expect(await screen.findByText('350,000원')).toBeTruthy();
    expect(screen.getByText('일반 입주 · 짐 없음')).toBeTruthy();
    expect(screen.getByText('방 2개 · 복층 아님')).toBeTruthy();
    expect(screen.getByText('화장실 2 · 베란다 0 · 엘리베이터 없음')).toBeTruthy();
    expect(screen.queryByText('1 / 3')).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: '상담 신청' }));

    await pickHour('오전 방문', '오전 방문 선택');
    expect(await screen.findByText('오전 방문')).toBeTruthy();
    expect(callsTo(calls, 'GET', '/v1/slots')[0]?.query).toContain('quote=true');
    await fireEvent.press(lastButton('다음'));
    await fireEvent.press(lastButton('상담 신청'));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/bookings')).toHaveLength(1));
    const body = json(callsTo(calls, 'POST', '/v1/bookings')[0]!);
    expect(body).toMatchObject({ service_code: 'move_in', consult: true, address_id: 'a1', coupon_id: null });
    expect(body.answers).toMatchObject({
      cleaning_type: 'normal_move_in',
      luggage: 'empty',
      building: 'other',
      home_type: null,
      layout: 'two_rooms',
      duplex: false,
      bathrooms: 2,
      elevator: false,
      floor_3_or_higher: true,
      ac_addons: [],
    });
  });

  it('the older move chooser (kept, not linked from home in Version 1) still leads into the questions', async () => {
    const groups: Server = (call) =>
      call.path === '/v1/service-groups'
        ? {
            body: {
              groups: [
                {
                  code: 'moving',
                  title: { ko: '이사·입주' },
                  chooser: 'move',
                  icon: 'svc_move',
                  services: ['move_in'],
                  config: { home_types: ['apartment'] },
                },
              ],
            },
          }
        : server()(call);
    await setup(ROUTES, groups, '/move?group=moving');
    expect(await screen.findByText('어떤 집으로 입주하시나요?')).toBeTruthy();
    expect(screen.queryByText('아파트')).toBeNull();
    await fireEvent.press(screen.getByText('신축'));
    await fireEvent.press(await screen.findByText('아파트'));
    expect(screen.queryByText('빌라·주택')).toBeNull();
    await fireEvent.press(await screen.findByText('일반 입주'));
    await fireEvent.press(screen.getByRole('button', { name: '다음' }));
    expect(await screen.findByText('2 / 3')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: '뒤로' }));
    expect(await screen.findByText('1 / 3')).toBeTruthy();
  });
});

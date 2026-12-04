import { describe, expect, it } from '@jest/globals';

import {
  adminBooking,
  adminBookings,
  adminCancelBooking,
  applyCoupon,
  cancelBooking,
  cancelPreview,
  confirmWithRetry,
  createFirstAdmin,
  download,
  isApiError,
  listBookings,
  parseQuoteBody,
  privacyExport,
  requestConsultation,
  sendPaymentRequest,
  startBalanceCheckout,
  startCheckout,
  tossPayUrl,
  upload,
  withQuery,
  type CheckoutIntent,
} from '../src';
import { actionId, createIdempotency, isFinalAnswer, randomKey } from '../src/idempotency';
import { fakeApi, type FakeCall } from '../src/testing';

const booking = (extra: Record<string, unknown> = {}) => ({
  id: 'b1',
  number: 'U-1',
  service_code: 'sofa',
  status: 0,
  visit_date: '2026-12-01',
  start_hour: 10,
  estimate: 90_000,
  final_price: null,
  created_at: '2026-11-26T00:00:00Z',
  ...extra,
});

const intent: CheckoutIntent = {
  id: 'c1',
  amount: 70_000,
  total: 70_000,
  points: 0,
  order_name: '소파 청소',
  method: 'card',
  gateway: 'tosspayments',
  store_id: null,
  channel_key: 'test_ck_x',
};

describe('idempotency keys', () => {
  it('keeps one key per action until settled', () => {
    let n = 0;
    const store = createIdempotency(() => `k${++n}`);
    expect(store.keyFor('a')).toBe('k1');
    expect(store.keyFor('a')).toBe('k1');
    expect(store.keyFor('b')).toBe('k2');
    store.settle('a');
    expect(store.keyFor('a')).toBe('k3');
  });
  it('treats only real, non-5xx, non-in-progress answers as final', () => {
    expect([0, 200, 409, 500, 503].map((st) => isFinalAnswer(st))).toEqual([false, true, true, false, false]);
    expect(isFinalAnswer(409, 'idempotency_in_progress')).toBe(false);
    expect(actionId('POST', '/p', { a: 1 })).toBe('POST /p {"a":1}');
  });
  it('makes 32-hex keys with or without WebCrypto', () => {
    expect(randomKey()).toMatch(/^[0-9a-f]{32}$/);
    const c = globalThis.crypto;
    Object.defineProperty(globalThis, 'crypto', { value: undefined, configurable: true });
    try {
      expect(randomKey()).toMatch(/^[0-9a-f]{32}$/);
    } finally {
      Object.defineProperty(globalThis, 'crypto', { value: c, configurable: true });
    }
  });
});

describe('V1 customer calls', () => {
  it('sends the consult body with an Idempotency-Key that survives a timeout-like failure', async () => {
    let fail = true;
    const { api, calls } = fakeApi((c) => {
      if (c.path !== '/v1/bookings') return undefined;
      if (fail) {
        fail = false;
        return { status: 503, body: { error: { code: 'unavailable' } } };
      }
      return { body: booking() };
    });
    const draft = { service_code: 'sofa', counts: [1], address_id: 'a1', visit_date: '2026-12-01', start_hour: 10 };
    await expect(requestConsultation(api, draft)).rejects.toMatchObject({ status: 503 });
    await expect(requestConsultation(api, draft)).resolves.toMatchObject({ id: 'b1', status: 0 });
    const [first, second] = calls;
    expect(first?.body).toMatchObject({ consult: true, coupon_id: null, counts: [1] });
    expect(first?.headers.get('Idempotency-Key')).toMatch(/^[0-9a-f]{32}$/);
    expect(second?.headers.get('Idempotency-Key')).toBe(first?.headers.get('Idempotency-Key'));
    // Final answer: the next request is a new action.
    await requestConsultation(api, draft);
    expect(calls[2]?.headers.get('Idempotency-Key')).not.toBe(first?.headers.get('Idempotency-Key'));
  });

  it('refuses a too-many-requests answer with its code', async () => {
    const { api } = fakeApi(() => ({ status: 409, body: { error: { code: 'too_many_open_requests' } } }));
    const e = await requestConsultation(api, {
      service_code: 's',
      address_id: 'a',
      visit_date: '2026-12-01',
      start_hour: 9,
    }).catch((x: unknown) => x);
    expect(isApiError(e, 'too_many_open_requests')).toBe(true);
  });

  it('checks the coupon answer: due = price - discount', async () => {
    const good = fakeApi(() => ({
      body: booking({ final_price: 80_000, discount: 10_000, deposit: 70_000, coupon_id: 'k' }),
    }));
    await expect(applyCoupon(good.api, 'b1', 'k')).resolves.toMatchObject({ deposit: 70_000 });
    expect(good.calls[0]).toMatchObject({ method: 'POST', path: '/v1/bookings/b1/coupon', body: { coupon_id: 'k' } });
    const bad = fakeApi(() => ({ body: booking({ final_price: 80_000, discount: 10_000, deposit: 80_000 }) }));
    await expect(applyCoupon(bad.api, 'b1', 'k')).rejects.toMatchObject({ code: 'bad_response' });
    const over = fakeApi(() => ({ body: booking({ final_price: 5_000, discount: 10_000, deposit: 0 }) }));
    await expect(applyCoupon(over.api, 'b1', null)).rejects.toMatchObject({ code: 'bad_response' });
    const text = fakeApi(() => ({ body: booking({ final_price: '80000', deposit: 80_000 }) }));
    await expect(applyCoupon(text.api, 'b1', null)).rejects.toMatchObject({ code: 'bad_response' });
    // deposit_mode percent: the coupon comes off the 잔금 first, so the deposit stays below price - discount.
    const split = fakeApi(() => ({
      body: booking({ final_price: 300_000, discount: 20_000, deposit: 30_000, coupon_id: 'k' }),
    }));
    await expect(applyCoupon(split.api, 'b1', 'k')).resolves.toMatchObject({ deposit: 30_000 });
  });

  it('starts a Toss checkout for the 잔금 after the work', async () => {
    const { api, calls } = fakeApi(() => ({ body: intent }));
    await expect(startBalanceCheckout(api, 'b1', 'card')).resolves.toMatchObject({ channel_key: 'test_ck_x' });
    expect(calls[0]).toMatchObject({
      method: 'POST',
      path: '/v1/checkouts',
      body: { kind: 'balance', booking_id: 'b1', method: 'card' },
    });
    expect(calls[0]?.headers.get('Idempotency-Key')).toBeTruthy();
  });

  it('starts a Toss checkout for the full amount and refuses any other gateway', async () => {
    const { api, calls } = fakeApi(() => ({ body: intent }));
    const p = {
      booking_id: 'b1',
      method: 'card',
      expected_deposit: 70_000,
      expected_final_price: 80_000,
      expected_quote_message_id: 'q1',
    };
    await expect(startCheckout(api, p)).resolves.toMatchObject({ channel_key: 'test_ck_x' });
    expect(calls[0]?.body).toEqual({ kind: 'deposit', ...p });
    expect(calls[0]?.headers.get('Idempotency-Key')).toBeTruthy();
    const portone = fakeApi(() => ({ body: { ...intent, gateway: 'portone' } }));
    await expect(startCheckout(portone.api, p)).rejects.toMatchObject({ code: 'bad_response' });
    const off = fakeApi(() => ({ body: { ...intent, amount: 1 } }));
    await expect(startCheckout(off.api, p)).rejects.toMatchObject({ code: 'bad_response' });
  });

  it('builds the hosted Toss page address', () => {
    const { api } = fakeApi(() => undefined);
    const url = new URL(tossPayUrl(api, intent, { app: 'uzipsapay://', phone: '01012345678' }));
    expect(url.origin + url.pathname).toBe('https://api.test/pay/toss.html');
    expect(Object.fromEntries(url.searchParams)).toEqual({
      checkout: 'c1',
      channel: 'test_ck_x',
      amount: '70000',
      method: 'card',
      name: '소파 청소',
      phone: '01012345678',
      app: 'uzipsapay://',
    });
  });

  it('confirms with retries after 1, 2 and 4 s, then reports pending', async () => {
    const waits: number[] = [];
    const sleep = async (ms: number) => void waits.push(ms);
    const pending = fakeApi(() => ({ status: 409, body: { error: { code: 'payment_pending' } } }));
    await expect(confirmWithRetry(pending.api, 'c1', 'p1', sleep)).resolves.toEqual({ status: 'pending' });
    expect(waits).toEqual([1000, 2000, 4000]);
    expect(pending.calls).toHaveLength(4);
    // `payment_pending` is an answer: asking again needs a new key, or the server would replay "pending".
    expect(new Set(pending.calls.map((c) => c.headers.get('Idempotency-Key'))).size).toBe(4);

    let n = 0;
    const later = fakeApi(() =>
      ++n < 2 ? { status: 502, body: {} } : { body: { status: 'paid', booking_id: 'b1', virtual_account: null } },
    );
    await expect(confirmWithRetry(later.api, 'c1', 'p1', sleep)).resolves.toMatchObject({ status: 'paid' });
    // No usable answer (5xx): the retry replays the same key.
    expect(later.calls[1]?.headers.get('Idempotency-Key')).toBe(later.calls[0]?.headers.get('Idempotency-Key'));

    const refused = fakeApi(() => ({ status: 409, body: { error: { code: 'price_changed' } } }));
    await expect(confirmWithRetry(refused.api, 'c1', 'p1', sleep)).rejects.toMatchObject({ code: 'price_changed' });
    const odd = fakeApi(() => ({ body: { status: 'weird', booking_id: 'b1' } }));
    await expect(confirmWithRetry(odd.api, 'c1', 'p1', sleep)).rejects.toMatchObject({ code: 'bad_response' });
  });

  it('checks the cancel preview and cancels with the accepted fee', async () => {
    const ok = {
      can_cancel: true,
      days_before: 3,
      percent: 0,
      paid: 70_000,
      fee: 0,
      refund: 70_000,
      reschedule_allowed: false,
    };
    const { api, calls } = fakeApi((c) => (c.method === 'GET' ? { body: ok } : { status: 204 }));
    await expect(cancelPreview(api, 'b1')).resolves.toMatchObject({ refund: 70_000 });
    await expect(cancelBooking(api, 'b1', 0, '일정 변경')).resolves.toBeUndefined();
    expect(calls[1]).toMatchObject({ path: '/v1/bookings/b1/cancel', body: { accepted_fee: 0, reason: '일정 변경' } });
    expect(calls[1]?.headers.get('Idempotency-Key')).toBeTruthy();
    const bad = fakeApi(() => ({ body: { ...ok, refund: 90_000 } }));
    await expect(cancelPreview(bad.api, 'b1')).rejects.toMatchObject({ code: 'bad_response' });
  });

  it('pages lists with the X-Next-Cursor header and checks every row', async () => {
    const { api, calls } = fakeApi(() => ({ body: [booking()], headers: { 'X-Next-Cursor': 'n2' } }));
    await expect(listBookings(api)).resolves.toMatchObject({ items: [{ id: 'b1' }], next: 'n2' });
    await listBookings(api, 'n2');
    expect(calls[1]?.query).toBe('?cursor=n2');
    const last = fakeApi(() => ({ body: [] }));
    await expect(listBookings(last.api)).resolves.toEqual({ items: [], next: null });
    const notList = fakeApi(() => ({ body: { items: [] } }));
    await expect(listBookings(notList.api)).rejects.toMatchObject({ code: 'bad_response' });
    const badRow = fakeApi(() => ({ body: [booking({ deposit: -5 })] }));
    await expect(listBookings(badRow.api)).rejects.toMatchObject({ code: 'bad_response' });
  });

  it('reads payment card bodies, rejecting malformed ones', () => {
    const body = { booking_id: 'b1', final_price: 1, deposit: 1, service_code: 's', visit_date: 'd', start_hour: 9 };
    expect(parseQuoteBody(body)).toMatchObject({ final_price: 1 });
    expect(parseQuoteBody({ ...body, deposit: '1' })).toBeNull();
    expect(parseQuoteBody({ ...body, pay_due_at: '2026-11-28T00:00:00Z' })?.pay_due_at).toBe('2026-11-28T00:00:00Z');
    expect(parseQuoteBody({ ...body, pay_due_at: 5 })).toBeNull();
  });

  it('uploads a file as multipart with the long timeout and returns its URL', async () => {
    const { api, calls } = fakeApi(() => ({ body: { url: 'https://api.test/v1/files/x.jpg' } }));
    await expect(upload(api, new Blob(['x'], { type: 'image/jpeg' }), 'x.jpg')).resolves.toBe(
      'https://api.test/v1/files/x.jpg',
    );
    expect(calls[0]?.headers.get('Content-Type')).toMatch(/^multipart\/form-data/);
    await expect(upload(api, { uri: 'file:///x.jpg', name: 'x.jpg', type: 'image/jpeg' })).resolves.toContain('x.jpg');
    const none = fakeApi(() => ({ body: {} }));
    await expect(upload(none.api, new Blob(['x']))).rejects.toMatchObject({ code: 'bad_response' });
  });

  it('builds query strings without empty values', () => {
    expect(withQuery('/p', { a: 1, b: null, c: undefined, d: '', e: false })).toBe('/p?a=1&e=false');
    expect(withQuery('/p')).toBe('/p');
  });
});

describe('V1 console calls', () => {
  it('sends the payment request body built from the form', async () => {
    const { api, calls } = fakeApi(() => ({ body: {} }));
    await sendPaymentRequest(
      api,
      'b1',
      { final_price: 80_000, visit_date: '2026-12-02', start_hour: 9, note: '' },
      true,
    );
    expect(calls[0]).toMatchObject({
      path: '/v1/admin/bookings/b1/send-quote',
      body: {
        final_price: 80_000,
        quote_id: null,
        note: null,
        visit_date: '2026-12-02',
        start_hour: 9,
        override: true,
      },
    });
  });

  it('cancels with a refund amount and an Idempotency-Key, and filters the schedule', async () => {
    const { api, calls } = fakeApi((c: FakeCall) =>
      c.method === 'GET' ? { body: [booking({ status: 1 })] } : { body: {} },
    );
    await adminCancelBooking(api, 'b1', null);
    expect(calls[0]).toMatchObject({ body: { refund_amount: null } });
    expect(calls[0]?.headers.get('Idempotency-Key')).toBeTruthy();
    await adminBookings(api, { status: 0, from: '2026-11-26', q: null, limit: 100 });
    expect(calls[1]?.query).toBe('?status=0&from=2026-11-26&limit=100');
    await adminBookings(api, { area: 'jeonnam-naju-si' });
    expect(calls[2]?.query).toBe('?area=jeonnam-naju-si');
  });

  it('checks the booking inside the detail answer', async () => {
    const { api } = fakeApi(() => ({
      body: { booking: booking({ status: 1, final_price: 80_000 }), customer: { name: '김' } },
    }));
    await expect(adminBooking(api, 'b1')).resolves.toMatchObject({
      booking: { final_price: 80_000 },
      customer: { name: '김' },
    });
    const bad = fakeApi(() => ({ body: { customer: {} } }));
    await expect(adminBooking(bad.api, 'b1')).rejects.toMatchObject({ code: 'bad_response' });
  });

  it('creates the first admin, then signs in with the same password', async () => {
    const { api, calls } = fakeApi(
      (c) =>
        c.path === '/v1/setup/admin'
          ? { body: { ok: true } }
          : { body: { access_token: 'a', refresh_token: 'r', role: 'staff_admin', subject: 'u1' } },
      'console',
    );
    await createFirstAdmin(api, { code: 'ABCD', name: '대표', email: 'o@x.kr', password: 'pw-long-enough' });
    expect(calls.map((c) => c.path)).toEqual(['/v1/setup/admin', '/v1/auth/staff/login']);
    expect(api.session.snapshot()).toMatchObject({ signedIn: true, role: 'staff_admin' });
  });

  it('downloads CSV bytes and maps a refusal to its code', async () => {
    let allowed = false;
    const { api } = fakeApi(() =>
      allowed ? { body: 'id,name' } : { status: 403, body: { error: { code: 'stepup_required' } } },
    );
    await expect(privacyExport(api, 'u1')).rejects.toMatchObject({ code: 'stepup_required' });
    allowed = true;
    const blob = await privacyExport(api, 'u1');
    expect(await blob.text()).toBe('"id,name"');
    await expect(download(api, 'POST', '/v1/x', { body: { a: 1 } })).resolves.toBeInstanceOf(Blob);
  });
});

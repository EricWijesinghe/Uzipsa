import { describe, expect, it } from '@jest/globals';

import { backoffSeconds, bindRealtime, queryKeys, Realtime, socketUrl, staleKeys, type SocketLike } from '../src';
import { fakeApi } from '../src/testing';

class FakeSocket implements SocketLike {
  onopen: (() => void) | null = null;
  onmessage: ((e: { data: unknown }) => void) | null = null;
  onclose: (() => void) | null = null;
  onerror: (() => void) | null = null;
  closed = false;
  constructor(readonly url: string) {}
  close() {
    this.closed = true;
    this.onclose?.();
  }
}

const tick = () => new Promise((r) => setTimeout(r, 0));

async function setup(ticketStatus: () => number = () => 200) {
  let n = 0;
  const { api, calls, store } = fakeApi((c) =>
    c.path === '/v1/realtime/ticket'
      ? ticketStatus() === 200
        ? { body: { ticket: `t${++n}` } }
        : { status: ticketStatus(), body: { error: { code: 'unavailable' } } }
      : undefined,
  );
  await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'customer', subject: 's' });
  const sockets: FakeSocket[] = [];
  const timers: { fn: () => void; ms: number }[] = [];
  const rt = new Realtime(api, {
    socket: (url) => {
      const s = new FakeSocket(url);
      sockets.push(s);
      return s;
    },
    random: () => 0.5,
    setTimer: (fn, ms) => timers.push({ fn, ms }),
    clearTimer: () => undefined,
  });
  const events: string[] = [];
  rt.subscribe((e) => events.push(e.type));
  return { api, calls, store, rt, sockets, timers, events };
}

describe('realtime', () => {
  it('computes the backoff and the socket address', () => {
    expect([0, 1, 4, 5, 9].map((a) => backoffSeconds(a, () => 0))).toEqual([1, 2, 16, 30, 30]);
    expect(socketUrl('https://uzipsa.co.kr', 'a b')).toBe('wss://uzipsa.co.kr/v1/ws?ticket=a%20b');
    expect(socketUrl('http://localhost:8080', 't')).toBe('ws://localhost:8080/v1/ws?ticket=t');
  });

  it('connects with a ticket and passes frames on', async () => {
    const { rt, sockets, events } = await setup();
    rt.connect();
    rt.connect(); // already connecting: no second socket
    await tick();
    expect(sockets).toHaveLength(1);
    expect(sockets[0]?.url).toBe('wss://api.test/v1/ws?ticket=t1');
    sockets[0]?.onopen?.();
    sockets[0]?.onmessage?.({ data: JSON.stringify({ type: 'chat.message', data: { message: {} } }) });
    sockets[0]?.onmessage?.({ data: 'not json' });
    sockets[0]?.onmessage?.({ data: JSON.stringify({ nope: 1 }) });
    expect(events).toEqual(['chat.message']);
  });

  it('emits resync on a drop, backs off, and resyncs again after reconnecting', async () => {
    const { rt, sockets, timers, events } = await setup();
    rt.connect();
    await tick();
    sockets[0]?.onopen?.();
    sockets[0]?.onerror?.();
    expect(events).toEqual(['resync']);
    expect(timers[0]?.ms).toBe(1500);
    timers[0]?.fn();
    await tick();
    expect(sockets).toHaveLength(2);
    sockets[1]?.onopen?.();
    expect(events).toEqual(['resync', 'resync']);
  });

  it('retries a failed ticket with growing waits and stops when signed out', async () => {
    let status = 503;
    const { api, rt, timers, sockets } = await setup(() => status);
    rt.connect();
    await tick();
    expect(timers.map((t) => t.ms)).toEqual([1500]);
    timers[0]?.fn();
    await tick();
    expect(timers.map((t) => t.ms)).toEqual([1500, 2500]);
    await api.session.clear();
    timers[1]?.fn();
    await tick();
    expect(timers).toHaveLength(2);
    expect(sockets).toHaveLength(0);
    status = 200;
  });

  it('drops a ticket that arrives after disconnect, and reconnect resets the backoff', async () => {
    const { rt, sockets, events } = await setup();
    rt.connect();
    rt.disconnect();
    await tick();
    expect(sockets).toHaveLength(0);
    rt.reconnect();
    expect(events).toEqual(['resync']);
    await tick();
    expect(sockets).toHaveLength(1);
    rt.disconnect();
    expect(sockets[0]?.closed).toBe(true);
    expect(events).toEqual(['resync']);
  });
});

describe('bindRealtime', () => {
  it('maps events to stale query keys', () => {
    expect(staleKeys({ type: 'resync' }, 'customer')).toBeNull();
    expect(staleKeys({ type: 'chat.message', data: { message: {} as never } }, 'customer')).toEqual([queryKeys.chat]);
    expect(staleKeys({ type: 'booking.status', data: { booking_id: 'b1' } }, 'customer')).toEqual([
      queryKeys.bookings,
      ['booking', 'b1'],
    ]);
    expect(staleKeys({ type: 'booking.cancelled', data: {} }, 'customer')).toEqual([queryKeys.bookings]);
    expect(staleKeys({ type: 'other' }, 'customer')).toEqual([]);
    expect(staleKeys({ type: 'chat.message', data: {} }, 'console')).toEqual([queryKeys.admin]);
    expect(staleKeys({ type: 'call.updated', data: { call_id: 7 } }, 'console')).toEqual([
      ['admin', 'calls', 'live'],
      ['admin', 'calls', 'detail', 7],
    ]);
    expect(staleKeys({ type: 'call.updated' }, 'console')).toEqual([
      ['admin', 'calls', 'live'],
      ['admin', 'calls', 'detail'],
    ]);
  });

  it('invalidates the queries for each event', async () => {
    const { rt, sockets } = await setup();
    const seen: unknown[] = [];
    const off = bindRealtime({ invalidateQueries: async (f) => void seen.push(f?.queryKey ?? 'all') }, rt, 'customer');
    rt.connect();
    await tick();
    sockets[0]?.onmessage?.({ data: JSON.stringify({ type: 'booking.completed', data: { booking_id: 'b9' } }) });
    sockets[0]?.close();
    expect(seen).toEqual([['bookings'], ['booking', 'b9'], 'all']);
    off();
    rt.reconnect();
    expect(seen).toHaveLength(3);
    rt.disconnect();
  });
});

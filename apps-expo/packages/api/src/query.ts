// Query keys both apps use, and the realtime binding that turns server events into refetches
// (replaces Flutter's bookingsVersion / dataVersion / LiveReload).

import type { Realtime } from './realtime';
import type { RealtimeEvent } from './v1';

/** Keys screens must use so events reach them. Lists are prefixes: `['bookings']` covers every page and filter. */
export const queryKeys = {
  me: ['me'] as const,
  coupons: ['coupons'] as const,
  addresses: ['addresses'] as const,
  bookings: ['bookings'] as const,
  booking: (id: string) => ['booking', id] as const,
  chat: ['chat'] as const,
  thread: (id: string) => ['chat', id] as const,
  notifications: ['notifications'] as const,
  /** Console: every admin list and detail lives under this prefix. */
  admin: ['admin'] as const,
};

/** The one method of TanStack's QueryClient the binding needs. */
export interface Invalidator {
  invalidateQueries(filters?: { queryKey?: readonly unknown[] }): Promise<void>;
}

/** Keys an event makes stale; null means everything (resync after a gap). */
export function staleKeys(e: RealtimeEvent, app: 'customer' | 'console'): (readonly unknown[])[] | null {
  if (e.type === 'resync') return null;
  // A call event (start, every ring, end) only touches the live board and that call's panel; the log, stats and
  // attribution would refetch on every open console several times per call.
  if (app === 'console' && e.type === 'call.updated') {
    const callId = (e.data as { call_id?: unknown } | undefined)?.call_id;
    const detail = [...queryKeys.admin, 'calls', 'detail'];
    return [[...queryKeys.admin, 'calls', 'live'], typeof callId === 'number' ? [...detail, callId] : detail];
  }
  // The console refetches its lists and badges on any other event, as the Flutter console did.
  if (app === 'console') return [queryKeys.admin];
  if (e.type === 'chat.message') return [queryKeys.chat];
  if (e.type.startsWith('booking.')) {
    const bookingId = (e.data as { booking_id?: unknown } | undefined)?.booking_id;
    return typeof bookingId === 'string' ? [queryKeys.bookings, queryKeys.booking(bookingId)] : [queryKeys.bookings];
  }
  return [];
}

/** Invalidates the matching queries on every realtime event. Returns the unsubscribe function. */
export function bindRealtime(client: Invalidator, realtime: Realtime, app: 'customer' | 'console'): () => void {
  return realtime.subscribe((e) => {
    const keys = staleKeys(e, app);
    if (keys === null) void client.invalidateQueries();
    else keys.forEach((queryKey) => void client.invalidateQueries({ queryKey }));
  });
}

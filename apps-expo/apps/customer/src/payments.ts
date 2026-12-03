import { useInfiniteQuery, useQuery } from '@tanstack/react-query';

import { exportMe, page, useApi, type Booking, type Json } from '@uzipsa/api';
import { seoulDate, timeLabel, v1Stage, type DateLang } from '@uzipsa/domain';

/** One row of GET /v1/checkouts as the screens read it. */
export interface Checkout {
  id: string;
  bookingId: string;
  method: string;
  amount: number;
  status: string;
  createdAt: string;
}

const str = (v: unknown) => (typeof v === 'string' ? v : '');

export const toCheckout = (c: Json): Checkout => ({
  id: str(c.id),
  // A booking checkout gets its booking when it settles; the others pay an existing one.
  bookingId: str(c.result_booking_id) || str(c.booking_id),
  method: str(c.method),
  amount: typeof c.amount === 'number' ? c.amount : 0,
  status: str(c.status),
  createdAt: str(c.created_at),
});

/** 결제 내역 pages, newest first; the detail screen reads the same cache. */
export function useCheckouts() {
  const api = useApi();
  return useInfiniteQuery({
    queryKey: ['checkouts'],
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) => page<Json>(api, '/v1/checkouts', { cursor: pageParam }),
    getNextPageParam: (last) => last.next,
    select: (data) => data.pages.flatMap((p) => p.items).map(toCheckout),
  });
}

/** A paid checkout whose booking was cancelled, or one the server refunded itself (m04b instead of m04a). */
export const isRefund = (c: Checkout, b: Pick<Booking, 'status'> | undefined) =>
  c.status === 'refunded' ||
  c.status === 'refund_pending' ||
  (c.status === 'paid' && b !== undefined && v1Stage(b) === 'cancelled');

/** "11월 24일" / "Nov 24": the day in Korea of an instant. */
export const dayLabel = (at: string, lang: DateLang) =>
  new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', {
    month: lang === 'ko' ? 'long' : 'short',
    day: 'numeric',
    timeZone: 'UTC',
  }).format(new Date(`${seoulDate(new Date(at))}T00:00:00Z`));

/** "11월 24일 오후 6:14". */
export const stampLabel = (at: string, lang: DateLang) => `${dayLabel(at, lang)} ${timeLabel(at, lang)}`;

/**
 * Cash paid and refunded on one booking, from the customer's own data export (its payments rows).
 * shortcut: GET /v1/checkouts carries no refund amount and the Java answer must match the Rust reference; add a
 * `refunded` field to both servers' checkout list and drop this read then.
 */
export function useRefund(bookingNumber: string | undefined) {
  const api = useApi();
  return useQuery({
    queryKey: ['export'],
    enabled: !!bookingNumber,
    queryFn: () => exportMe(api),
    select: (doc) => {
      const rows = Array.isArray((doc as { payments?: unknown }).payments)
        ? ((doc as { payments: Json[] }).payments ?? [])
        : [];
      let paid = 0;
      let refunded = 0;
      for (const p of rows) {
        if (p.booking !== bookingNumber || p.kind === 'tip') continue;
        paid += typeof p.amount === 'number' ? p.amount : 0;
        refunded += typeof p.refunded_amount === 'number' ? p.refunded_amount : 0;
      }
      return { paid, refunded };
    },
  });
}

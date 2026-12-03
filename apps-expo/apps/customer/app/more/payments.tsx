import { useRouter } from 'expo-router';

import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, ListRow, SecondaryButton, Txt, light } from '@uzipsa/ui';

import { useBooking } from '../../src/api';
import { methodLabel } from '../../src/flow';
import { dayLabel, isRefund, useCheckouts, type Checkout } from '../../src/payments';
import { Loading, Screen } from '../../src/screen';

const STATUS: Record<string, MessageKey> = {
  paid: 'paid',
  refunded: 'payRefundPill',
  refund_pending: 'payStatusRefundPending',
  pending: 'payStatusPending',
  awaiting_deposit: 'payStatusPending',
};

/**
 * One payment: service, method · day · 결제 or 환불; a paid row opens 결제 상세 (m04a), a refunded one 환불 상세 (m04b).
 * shortcut: each row reads its booking for the service name (the list has none); fine for a page of 20, move the name
 * into GET /v1/checkouts if the history grows long.
 */
function PaymentRow({ c }: { c: Checkout }) {
  const { t, won, lang, service } = useT();
  const router = useRouter();
  const booking = useBooking(c.bookingId || null).data;
  const refund = isRefund(c, booking);
  const opens = c.status === 'paid' || refund;
  return (
    <ListRow
      inset={0}
      title={booking ? service(booking.service_code) : ''}
      subtitle={[
        methodLabel(c.method, t),
        c.createdAt ? dayLabel(c.createdAt, lang) : '',
        t(refund ? 'payRefundPill' : (STATUS[c.status] ?? 'payStatusClosed')),
      ]
        .filter(Boolean)
        .join(' · ')}
      trailing={
        <Txt weight="700" color={refund ? light.inkMuted : light.ink}>
          {won(c.amount)}
        </Txt>
      }
      onPress={opens ? () => router.push({ pathname: '/more/payment', params: { id: c.id } }) : undefined}
    />
  );
}

/** 결제 내역 (m04): the customer's checkouts, newest first, with "결제" wording (no 예약금 in Version 1). */
export default function Payments() {
  const { t } = useT();
  const list = useCheckouts();
  const items = list.data ?? [];
  return (
    <Screen title={t('payHistoryTitle')} onRefresh={() => void list.refetch()} refreshing={list.isRefetching}>
      {list.data === undefined ? <Loading error={list.error} onRetry={() => void list.refetch()} /> : null}
      {list.data && items.length === 0 ? <EmptyState message={t('payHistoryEmpty')} /> : null}
      {items.map((c, i) => (
        <PaymentRow key={c.id || String(i)} c={c} />
      ))}
      {list.hasNextPage ? <SecondaryButton label={t('audLoadMore')} onPress={() => void list.fetchNextPage()} /> : null}
    </Screen>
  );
}

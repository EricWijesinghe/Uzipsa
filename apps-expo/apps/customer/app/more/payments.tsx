import { useInfiniteQuery } from '@tanstack/react-query';

import { page, useApi, type Json } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, ListRow, SecondaryButton, Txt } from '@uzipsa/ui';

import { methodLabel } from '../../src/flow';
import { Loading, Screen } from '../../src/screen';

const STATUS: Record<string, MessageKey> = {
  paid: 'payStatusPaid',
  refunded: 'payStatusRefunded',
  refund_pending: 'payStatusRefundPending',
  pending: 'payStatusPending',
  awaiting_deposit: 'payStatusPending',
};
const str = (v: unknown) => (typeof v === 'string' ? v : '');

/** 결제 내역: the customer's checkouts, newest first, with "결제" wording (no 예약금 in Version 1). */
export default function Payments() {
  const { t, won } = useT();
  const api = useApi();
  const list = useInfiniteQuery({
    queryKey: ['checkouts'],
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) => page<Json>(api, '/v1/checkouts', { cursor: pageParam }),
    getNextPageParam: (last) => last.next,
  });
  const items = list.data?.pages.flatMap((p) => p.items) ?? [];
  return (
    <Screen title={t('payHistoryTitle')} onRefresh={() => void list.refetch()} refreshing={list.isRefetching}>
      {list.data === undefined ? <Loading error={list.error} onRetry={() => void list.refetch()} /> : null}
      {list.data && items.length === 0 ? <EmptyState message={t('payHistoryEmpty')} /> : null}
      {items.map((c, i) => (
        <ListRow
          key={str(c.id) || String(i)}
          title={str(c.order_name)}
          subtitle={[
            methodLabel(str(c.method), t),
            str(c.created_at).slice(0, 10).replace(/-/g, '.'),
            t(STATUS[str(c.status)] ?? 'payStatusClosed'),
          ]
            .filter(Boolean)
            .join(' · ')}
          trailing={<Txt weight="700">{typeof c.amount === 'number' ? won(c.amount) : ''}</Txt>}
        />
      ))}
      {list.hasNextPage ? <SecondaryButton label={t('audLoadMore')} onPress={() => void list.fetchNextPage()} /> : null}
    </Screen>
  );
}

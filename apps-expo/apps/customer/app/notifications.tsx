import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect } from 'react';

import { listNotifications, markNotificationsRead, queryKeys, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ListRow, SecondaryButton } from '@uzipsa/ui';

import { pick } from '../src/api';
import { momentLabel } from '../src/flow';
import { Loading, Screen } from '../src/screen';

/** 알림: paged, newest first; opening the screen marks them all read. */
export default function Notifications() {
  const { t, lang } = useT();
  const api = useApi();
  const queryClient = useQueryClient();
  const list = useInfiniteQuery({
    queryKey: queryKeys.notifications,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) => listNotifications(api, pageParam),
    getNextPageParam: (last) => last.next,
  });
  const items = list.data?.pages.flatMap((p) => p.items) ?? [];

  useEffect(() => {
    void markNotificationsRead(api)
      .then(() => queryClient.invalidateQueries({ queryKey: [...queryKeys.notifications, 'unread'] }))
      .catch(() => undefined); // the badge stays until the next visit
  }, [api, queryClient]);

  return (
    <Screen title={t('nAlerts')} onRefresh={() => void list.refetch()} refreshing={list.isRefetching}>
      {list.data === undefined ? <Loading error={list.error} onRetry={() => void list.refetch()} /> : null}
      {list.data && items.length === 0 ? <EmptyState art="news_megaphone" message={t('nEmpty')} /> : null}
      {items.map((n, i) => (
        <ListRow
          key={typeof n.id === 'string' ? n.id : String(i)}
          inset={0}
          title={pick(n.title, lang)}
          subtitle={[pick(n.body, lang), typeof n.created_at === 'string' ? momentLabel(n.created_at, lang) : '']
            .filter(Boolean)
            .join('\n')}
        />
      ))}
      {list.hasNextPage ? <SecondaryButton label={t('audLoadMore')} onPress={() => void list.fetchNextPage()} /> : null}
    </Screen>
  );
}

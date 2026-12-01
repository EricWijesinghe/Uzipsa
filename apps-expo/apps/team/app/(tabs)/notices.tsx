import { useQuery } from '@tanstack/react-query';

import { teamNotices, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ErrorRetry, light, StatusPill } from '@uzipsa/ui';
import { stagger } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { Busy, Card, FadeIn, T, TeamScreen } from '../../src/kit';

/** 공지: the office's notices for this caller (leaders, workers or both), pinned first. */
export default function Notices() {
  const api = useApi();
  const { t, error } = useT();
  const q = useQuery({ queryKey: teamKeys.notices, queryFn: () => teamNotices(api) });
  return (
    <TeamScreen title={t('tmTabNotices')} onRefresh={() => void q.refetch()} refreshing={q.isRefetching}>
      {q.isPending ? (
        <Busy />
      ) : q.isError ? (
        <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />
      ) : q.data.length === 0 ? (
        <FadeIn>
          <EmptyState message={t('tmNoNotices')} />
        </FadeIn>
      ) : (
        q.data.map((n, i) => (
          <FadeIn key={n.id} delay={Math.min(i, stagger.max) * stagger.step}>
            <Card>
              {n.pinned ? <StatusPill tone="requested" label={t('tmPinned')} /> : null}
              <T variant="titleSmall" weight="700">
                {n.title}
              </T>
              <T variant="small" color={light.inkMuted}>
                {n.created_at.slice(0, 10)}
              </T>
              <T>{n.body}</T>
            </Card>
          </FadeIn>
        ))
      )}
    </TeamScreen>
  );
}

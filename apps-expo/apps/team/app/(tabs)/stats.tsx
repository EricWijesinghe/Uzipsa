import { useQuery, type UseQueryResult } from '@tanstack/react-query';
import { useState, type ReactNode } from 'react';
import { StyleSheet, View } from 'react-native';

import { myCapabilities, teamStats, useApi, workerStats, type TeamStats, type WorkerStats } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ErrorRetry, FilterChips, light, space } from '@uzipsa/ui';

import { teamKeys } from '../../src/api';
import { percent, statsRange, type StatsSpan } from '../../src/comms';
import { Busy, Card, FadeIn, T, TeamScreen } from '../../src/kit';

/** Label above, the number large: read at a glance outdoors. */
function Stat({ label, value, note }: { label: string; value: string; note?: string }) {
  return (
    <Card>
      <T variant="label" color={light.inkMuted}>
        {label}
      </T>
      <T variant="title" weight="700">
        {value}
      </T>
      {note ? <T color={light.inkSoft}>{note}</T> : null}
    </Card>
  );
}

function Loaded<D>({ q, children }: { q: UseQueryResult<D>; children: (d: D) => ReactNode }) {
  const { t, error } = useT();
  if (q.isPending) return <Busy />;
  if (q.isError)
    return <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />;
  return <FadeIn style={s.stack}>{children(q.data)}</FadeIn>;
}

function LeaderStats({ d }: { d: TeamStats }) {
  const { t, won } = useT();
  return (
    <>
      <Stat label={t('tmStatRevenue')} value={won(d.revenue)} />
      <Stat
        label={t('tmStatJobs')}
        value={t('crwJobsDone', { done: d.jobs_done, assigned: d.jobs_assigned })}
        note={d.jobs_cancelled > 0 ? t('crwCancelled', { count: d.jobs_cancelled }) : undefined}
      />
      <Stat
        label={t('tmStatRating')}
        value={
          d.rating_avg === null
            ? t('crwNone')
            : t('crwRatingValue', { avg: d.rating_avg.toFixed(1), count: d.rating_count })
        }
      />
      <Stat
        label={t('tmStatOnTime')}
        value={
          d.on_time_rate === null
            ? t('crwNone')
            : t('crwOnTimeValue', { rate: percent(d.on_time_rate), onTime: d.on_time, checkedIn: d.checked_in })
        }
      />
    </>
  );
}

function WorkerView({ d }: { d: WorkerStats }) {
  const { t, won } = useT();
  return (
    <>
      <Stat
        label={t('tmStatPay')}
        value={won(d.pay)}
        note={d.days_wage_unset > 0 ? t('tmWageUnset', { count: d.days_wage_unset }) : undefined}
      />
      <Stat label={t('tmStatDaysWorked')} value={t('tmDays', { count: d.days_worked })} />
      <Stat label={t('tmStatPending')} value={t('tmDays', { count: d.days_pending })} />
    </>
  );
}

/** 통계: a leader's jobs, revenue, ratings and on-time arrivals; a worker's days and pay. Only the caller's own. */
export default function Stats() {
  const api = useApi();
  const { t, error } = useT();
  const [span, setSpan] = useState<StatsSpan>('week');
  const [from, to] = statsRange(span);
  const me = useQuery({ queryKey: teamKeys.me, queryFn: () => myCapabilities(api) });
  const worker = me.data?.actor === 'worker';
  const known = me.data !== undefined;
  const leaderQ = useQuery({
    queryKey: [...teamKeys.stats(from, to), 'leader'],
    queryFn: () => teamStats(api, from, to),
    enabled: known && !worker,
  });
  const workerQ = useQuery({
    queryKey: [...teamKeys.stats(from, to), 'worker'],
    queryFn: () => workerStats(api, from, to),
    enabled: known && worker,
  });
  const refetch = () => void (worker ? workerQ.refetch() : leaderQ.refetch());
  return (
    <TeamScreen
      title={t('tmTabStats')}
      onRefresh={refetch}
      refreshing={worker ? workerQ.isRefetching : leaderQ.isRefetching}
    >
      <FilterChips
        inset={0}
        options={[
          { key: 'week' as const, label: t('tmStatsWeek') },
          { key: 'month' as const, label: t('tmStatsMonth') },
        ]}
        value={span}
        onChange={setSpan}
      />
      <View style={s.stack}>
        {me.isError ? (
          <ErrorRetry message={error(me.error)} retryLabel={t('retry')} onRetry={() => void me.refetch()} />
        ) : !known ? (
          <Busy />
        ) : worker ? (
          <Loaded q={workerQ}>{(d) => <WorkerView d={d} />}</Loaded>
        ) : (
          <Loaded q={leaderQ}>{(d) => <LeaderStats d={d} />}</Loaded>
        )}
      </View>
    </TeamScreen>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.md },
});

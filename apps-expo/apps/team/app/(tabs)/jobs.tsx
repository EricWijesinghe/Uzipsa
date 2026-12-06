import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { Pressable, StyleSheet, View, type GestureResponderEvent } from 'react-native';

import { teamJobs, useApi, type TeamJob } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ErrorRetry, light, space, StatusPill } from '@uzipsa/ui';
import { flowTo, stagger } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { addressLine, jobPillKey, spanRange, statusTone, type Span } from '../../src/jobs';
import { Busy, Card, Chips, FadeIn, T, TeamScreen } from '../../src/kit';
import { OfflineBanner, orStored, useOffline } from '../../src/offline';

/** One job: time, service and status; the customer and address only while the server opens them. */
export function JobRow({ job, onPress }: { job: TeamJob; onPress: (e: GestureResponderEvent) => void }) {
  const { t, service } = useT();
  const address = addressLine(job);
  return (
    <Pressable accessibilityRole="button" onPress={onPress}>
      <Card>
        <View style={s.rowTop}>
          <T variant="titleSmall" weight="700">
            {t('tmJobAt', { date: job.visit_date.slice(5).replace('-', '.'), hour: job.start_hour })}
          </T>
          <StatusPill tone={statusTone(job.status)} label={t(jobPillKey(job))} />
        </View>
        <T>{`${service(job.service_code)} · ${job.number}`}</T>
        <T color={light.inkSoft}>{job.customer_name}</T>
        {address ? (
          <T color={light.inkSoft}>{address}</T>
        ) : (
          <T color={light.inkMuted} variant="small">
            {t('tmCustomerHidden')}
          </T>
        )}
      </Card>
    </Pressable>
  );
}

/** The leader's jobs for today, tomorrow or the next seven days. */
export default function Jobs() {
  const api = useApi();
  const router = useRouter();
  const { t, error } = useT();
  const [span, setSpan] = useState<Span>('today');
  const [from, to] = spanRange(span);
  const { team } = useOffline();
  // A new span keeps the jobs on screen until its own answer arrives (no flash to the placeholder); rows keep their
  // keys, so a job in both spans stays put and only new rows fade in.
  const q = useQuery({
    queryKey: teamKeys.jobs(from, to),
    queryFn: () =>
      orStored(
        () => teamJobs(api, from, to),
        async () =>
          team
            ? ((await team.jobs.list()).filter(
                (j) => j.visit_date >= from && j.visit_date <= to,
              ) as unknown as TeamJob[])
            : null,
      ),
    placeholderData: keepPreviousData,
  });
  const spans = [
    { key: 'today' as const, label: t('tmToday') },
    { key: 'tomorrow' as const, label: t('tmTomorrow') },
    { key: 'week' as const, label: t('tmWeek') },
  ];
  return (
    <TeamScreen title={t('tmTabJobs')} onRefresh={() => void q.refetch()} refreshing={q.isRefetching}>
      <Chips options={spans} value={span} onChange={setSpan} />
      <OfflineBanner />
      {q.isPending ? (
        <Busy />
      ) : q.isError ? (
        <FadeIn>
          <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />
        </FadeIn>
      ) : q.data.length === 0 ? (
        <FadeIn key={span}>
          <EmptyState message={t('tmNoJobs')} />
        </FadeIn>
      ) : (
        q.data.map((job, i) => (
          <FadeIn key={job.id} delay={Math.min(i, stagger.max) * stagger.step}>
            <JobRow
              job={job}
              onPress={(e) =>
                flowTo(
                  () => router.push({ pathname: '/job/[id]', params: { id: job.id } }),
                  e.currentTarget,
                  `job-${job.id}`,
                )
              }
            />
          </FadeIn>
        ))
      )}
    </TeamScreen>
  );
}

const s = StyleSheet.create({
  rowTop: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.sm },
});

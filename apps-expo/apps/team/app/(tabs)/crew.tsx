import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Linking, Pressable, StyleSheet, Switch, View } from 'react-native';

import {
  answerWorkDay,
  askForWorkers,
  cancelAsk,
  freeWorkers,
  myCapabilities,
  myCrew,
  myWorkDays,
  releaseCrewDay,
  setDayOff,
  useApi,
  type CrewAsk,
  type CrewDay,
  type WorkerDay,
} from '@uzipsa/api';
import { dateLabel } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ErrorRetry, FilterChips, Field, light, space, StatusPill, useToast } from '@uzipsa/ui';
import { GlassDialog, stagger, useHeld } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import {
  ahead,
  canAnswer,
  dates,
  DAY_KEYS,
  dayTone,
  LEADER_DAYS_AHEAD,
  MAX_ASK,
  offDays,
  shortDate,
  WORKER_DAYS_AHEAD,
} from '../../src/crew';
import { dialUrl } from '../../src/jobs';
import { BigButton, Busy, Card, FadeIn, MIN_TOUCH_FIELD, Show, T, TeamScreen } from '../../src/kit';

const crewKey = ['team', 'crew'] as const;

/** 근무: a worker answers day offers and marks days off; a leader sees the crew and asks the office for workers. */
export default function Crew() {
  const api = useApi();
  const { t } = useT();
  const me = useQuery({ queryKey: teamKeys.me, queryFn: () => myCapabilities(api) });
  if (me.isPending) return <TeamScreen title={t('crTab')}>{<Busy />}</TeamScreen>;
  return me.data?.actor === 'worker' ? <WorkerDays /> : <LeaderCrew />;
}

/** Runs a change, shows its error, and refetches the tab. */
function useChange<A>(fn: (a: A) => Promise<unknown>, done?: Parameters<ReturnType<typeof useT>['t']>[0]) {
  const queryClient = useQueryClient();
  const toast = useToast();
  const { t, error } = useT();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      if (done) toast(t(done));
      void queryClient.invalidateQueries({ queryKey: crewKey });
    },
    onError: (e) => toast(error(e)),
  });
}

function WorkerDays() {
  const api = useApi();
  const { t, won, error, lang } = useT();
  const [from, to] = ahead(WORKER_DAYS_AHEAD);
  const q = useQuery({ queryKey: [...crewKey, 'worker', from, to], queryFn: () => myWorkDays(api, from, to) });
  const answer = useChange((a: { id: number; accept: boolean; reason?: string }) =>
    answerWorkDay(api, a.id, a.accept, a.reason),
  );
  const off = useChange((a: { date: string; off: boolean }) => setDayOff(api, a.date, a.off));
  const [rejecting, setRejecting] = useState<WorkerDay | null>(null);
  const [reason, setReason] = useState('');
  return (
    <TeamScreen title={t('crTab')} onRefresh={() => void q.refetch()} refreshing={q.isRefetching}>
      {q.isPending ? (
        <Busy />
      ) : q.isError ? (
        <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />
      ) : (
        <>
          <Show when={q.data.days.length === 0}>
            <EmptyState message={t('crNoDays')} />
          </Show>
          {q.data.days.map((d, i) => (
            <FadeIn key={d.id} delay={Math.min(i, stagger.max) * stagger.step}>
              <Card style={s.stack}>
                <View style={s.row}>
                  <T variant="titleSmall" weight="700">
                    {t('crDayWith', { date: shortDate(d.date), leader: d.team_name || d.leader_name || '-' })}
                  </T>
                  <StatusPill tone={dayTone(d.status)} label={t(DAY_KEYS[d.status])} />
                </View>
                <Show when={d.wage !== null}>
                  <T color={light.inkSoft}>{t('crWage', { amount: won(d.wage ?? 0) })}</T>
                </Show>
                {/* The worker's main decision on the big buttons a gloved thumb hits (BIG_BUTTON), like the leader's. */}
                <Show when={canAnswer(d, from)}>
                  <View style={s.stack}>
                    <BigButton
                      label={t('crAccept')}
                      disabled={answer.isPending}
                      onPress={() => answer.mutate({ id: d.id, accept: true })}
                    />
                    <BigButton
                      outline
                      label={t('crReject')}
                      onPress={() => setRejecting(d)}
                      disabled={answer.isPending}
                    />
                  </View>
                </Show>
                <Show when={!!d.leader_phone}>
                  <BigButton
                    outline
                    label={t('crCallLeader')}
                    onPress={() => void Linking.openURL(dialUrl('tel', d.leader_phone ?? ''))}
                  />
                </Show>
                <Show when={d.status === 'pending'}>
                  <T variant="small" color={light.inkMuted}>
                    {t('crAutoHint')}
                  </T>
                </Show>
              </Card>
            </FadeIn>
          ))}
          <Card style={s.stack}>
            <T variant="label" color={light.inkMuted}>
              {t('crDaysOff')}
            </T>
            {offDays(q.data.days).map(({ date, locked }) => {
              const isOff = q.data.days_off.includes(date);
              const disabled = locked || off.isPending;
              // The whole row is the target (56 pt, design spec §7); the switch shows the state.
              return (
                <Pressable
                  key={date}
                  style={[s.row, s.offRow]}
                  accessibilityRole="switch"
                  accessibilityLabel={t('crDayOffA11y', { date: shortDate(date) })}
                  accessibilityState={{ checked: isOff, disabled }}
                  disabled={disabled}
                  onPress={() => off.mutate({ date, off: !isOff })}
                >
                  <T color={locked ? light.inkMuted : light.ink}>{dateLabel(date, lang)}</T>
                  {/* Only a picture of the state: the row is the one switch a screen reader announces. */}
                  <View pointerEvents="none" aria-hidden importantForAccessibility="no-hide-descendants">
                    <Switch accessible={false} value={isOff} disabled={disabled} />
                  </View>
                </Pressable>
              );
            })}
          </Card>
        </>
      )}
      <GlassDialog
        visible={rejecting !== null}
        title={t('crReject')}
        body={t('crRejectAsk')}
        confirmLabel={t('crReject')}
        cancelLabel={t('tmCancel')}
        danger
        busy={answer.isPending}
        onCancel={() => {
          setRejecting(null);
          setReason('');
        }}
        onConfirm={() => {
          if (!rejecting) return;
          answer.mutate(
            { id: rejecting.id, accept: false, reason: reason.trim() || undefined },
            {
              onSettled: () => {
                setRejecting(null);
                setReason('');
              },
            },
          );
        }}
      >
        <Field
          accessibilityLabel={t('crReason')}
          placeholder={t('crReason')}
          value={reason}
          onChangeText={setReason}
          maxLength={200}
        />
      </GlassDialog>
    </TeamScreen>
  );
}

function LeaderCrew() {
  const api = useApi();
  const { t, won, error } = useT();
  const [from, to] = ahead(LEADER_DAYS_AHEAD);
  const q = useQuery({ queryKey: [...crewKey, 'leader', from, to], queryFn: () => myCrew(api, from, to) });
  const release = useChange((d: CrewDay) => releaseCrewDay(api, d.id), 'crReleased');
  const cancel = useChange((a: CrewAsk) => cancelAsk(api, a.id), 'crAskCancelled');
  const [asking, setAsking] = useState(false);
  const askHeld = useHeld(asking ? true : null);
  const [releasing, setReleasing] = useState<CrewDay | null>(null);
  // The dialog keeps the worker's name while it fades out.
  const releaseHeld = useHeld(releasing);
  // 요청 취소 asks first, like 근무 빼기 on the same screen.
  const [cancelling, setCancelling] = useState<CrewAsk | null>(null);
  const cancelHeld = useHeld(cancelling);
  return (
    <TeamScreen title={t('crTab')} onRefresh={() => void q.refetch()} refreshing={q.isRefetching}>
      <BigButton label={t('crAsk')} onPress={() => setAsking(true)} />
      {q.isPending ? (
        <Busy />
      ) : q.isError ? (
        <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />
      ) : (
        <>
          <Show when={q.data.days.length === 0}>
            <EmptyState message={t('crNoCrew')} />
          </Show>
          {q.data.days.map((d, i) => (
            <FadeIn key={d.id} delay={Math.min(i, stagger.max) * stagger.step}>
              <Card style={s.stack}>
                <View style={s.row}>
                  <T variant="titleSmall" weight="700">{`${shortDate(d.date)} · ${d.name}`}</T>
                  <StatusPill tone={dayTone(d.status)} label={t(DAY_KEYS[d.status])} />
                </View>
                <Show when={d.wage !== null}>
                  <T color={light.inkSoft}>{t('crWage', { amount: won(d.wage ?? 0) })}</T>
                </Show>
                <Show when={!!d.reject_reason}>
                  <T color={light.inkMuted}>{d.reject_reason ?? ''}</T>
                </Show>
                <Show when={!!d.phone}>
                  <BigButton
                    outline
                    label={t('crCallWorker')}
                    onPress={() => void Linking.openURL(dialUrl('tel', d.phone ?? ''))}
                  />
                </Show>
                {/* A day the worker already turned down has nothing to take off. */}
                <Show when={d.status !== 'rejected'}>
                  <BigButton outline label={t('crRelease')} onPress={() => setReleasing(d)} />
                </Show>
              </Card>
            </FadeIn>
          ))}
          {q.data.requests.map((a, i) => (
            <FadeIn key={`ask-${a.id}`} delay={Math.min(q.data.days.length + i, stagger.max) * stagger.step}>
              <Card style={s.stack}>
                <View style={s.row}>
                  <T weight="700">
                    {t('crAskLine', {
                      date: shortDate(a.date),
                      who: a.name ? a.name : t('crAskCount', { count: a.headcount }),
                    })}
                  </T>
                  <StatusPill
                    tone={a.status === 'approved' ? 'paid' : a.status === 'open' ? 'requested' : 'cancelled'}
                    label={t(ASK_KEYS[a.status])}
                  />
                </View>
                <Show when={a.status === 'open'}>
                  <BigButton
                    outline
                    label={t('crAskCancel')}
                    onPress={() => setCancelling(a)}
                    disabled={cancel.isPending}
                  />
                </Show>
              </Card>
            </FadeIn>
          ))}
        </>
      )}
      {askHeld ? <AskDialog visible={asking} onClose={() => setAsking(false)} /> : null}
      <GlassDialog
        visible={cancelling !== null}
        title={t('crAskCancel')}
        body={t('crAskCancelAsk', { date: cancelHeld ? shortDate(cancelHeld.date) : '' })}
        confirmLabel={t('crAskCancel')}
        cancelLabel={t('tmKeep')}
        danger
        busy={cancel.isPending}
        onCancel={() => setCancelling(null)}
        onConfirm={() => {
          if (cancelling) cancel.mutate(cancelling, { onSettled: () => setCancelling(null) });
        }}
      />
      <GlassDialog
        visible={releasing !== null}
        title={t('crRelease')}
        body={t('crReleaseAsk', { name: releaseHeld?.name ?? '' })}
        confirmLabel={t('crRelease')}
        cancelLabel={t('tmCancel')}
        danger
        busy={release.isPending}
        onCancel={() => setReleasing(null)}
        onConfirm={() => {
          if (releasing) release.mutate(releasing, { onSettled: () => setReleasing(null) });
        }}
      />
    </TeamScreen>
  );
}

const ASK_KEYS = {
  open: 'crAskOpen',
  approved: 'crAskApproved',
  declined: 'crAskDeclined',
  cancelled: 'crAskCancelledPill',
} as const;

/** 인력 요청: a day this week, how many workers or one named worker, and a note for the office. */
function AskDialog({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  const api = useApi();
  const { t } = useT();
  const days = dates(0, LEADER_DAYS_AHEAD + 1);
  const [date, setDate] = useState(days[1] ?? days[0] ?? '');
  const [count, setCount] = useState('1');
  const [who, setWho] = useState('');
  const [note, setNote] = useState('');
  const free = useQuery({ queryKey: [...crewKey, 'free', date], queryFn: () => freeWorkers(api, date) });
  const send = useChange(
    () =>
      askForWorkers(
        api,
        date,
        who
          ? { memberId: who, note: note.trim() || undefined }
          : {
              headcount: Number(count),
              note: note.trim() || undefined,
            },
      ),
    'crAskSent',
  );
  return (
    <GlassDialog
      visible={visible}
      title={t('crAsk')}
      confirmLabel={t('crAskSend')}
      cancelLabel={t('tmCancel')}
      busy={send.isPending}
      onCancel={onClose}
      onConfirm={() => send.mutate(undefined, { onSuccess: onClose })}
    >
      <FilterChips
        wrap
        inset={0}
        value={date}
        onChange={(d) => {
          setDate(d);
          setWho('');
        }}
        options={days.map((d) => ({ key: d, label: shortDate(d) }))}
      />
      <FilterChips
        wrap
        inset={0}
        value={who}
        onChange={setWho}
        options={[
          { key: '', label: t('crAnyone') },
          ...(free.data?.workers ?? []).map((w) => ({ key: w.id, label: w.name })),
        ]}
      />
      <Show when={!who}>
        <FilterChips
          wrap
          inset={0}
          value={count}
          onChange={setCount}
          options={Array.from({ length: MAX_ASK }, (_, i) => ({
            key: String(i + 1),
            label: t('crAskCount', { count: i + 1 }),
          }))}
        />
      </Show>
      <Field
        accessibilityLabel={t('crNote')}
        placeholder={t('crNote')}
        value={note}
        onChangeText={setNote}
        maxLength={300}
      />
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.sm },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.sm, flexWrap: 'wrap' },
  offRow: { minHeight: MIN_TOUCH_FIELD },
});

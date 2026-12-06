import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { Linking, StyleSheet, View } from 'react-native';

import { teamEntryCode, teamJob, useApi, type TeamJob } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { memoOp, stepOp, type OutboxOp } from '@uzipsa/offline';
import { ErrorRetry, Field, light, space, StatusPill } from '@uzipsa/ui';
import { flowName, GlassButton, GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { addressLine, dialUrl, jobPillKey, notesLines, statusTone } from '../../src/jobs';
import { BigButton, Busy, Card, FadeIn, SoftButton, T, TeamScreen } from '../../src/kit';
import { OfflineBanner, orStored, useOffline } from '../../src/offline';
import { nextStep, progressKey, shownProgress } from '../../src/progress';

type Code = { value: string | null; problem: string | null };
/** The server's memo limit (PartnerJobsRoutes.MAX_MEMO_CHARS). */
const MEMO_MAX = 1000;

/**
 * One job. Call and text buttons and the address show only while the server opens the customer; the door code is
 * fetched on demand on the visit day and lives in this screen's state only (never cached).
 */
export default function JobDetail() {
  const api = useApi();
  const router = useRouter();
  const { id = '' } = useLocalSearchParams<{ id: string }>();
  const { t, service, duration, error } = useT();
  const { team } = useOffline();
  const queryClient = useQueryClient();
  const q = useQuery({
    queryKey: teamKeys.job(id),
    queryFn: () =>
      orStored(
        () => teamJob(api, id),
        async () => ((await team?.jobs.get(id)) as TeamJob | null) ?? null,
      ),
  });
  const queued = useQuery({
    queryKey: [...teamKeys.job(id), 'queued'],
    queryFn: (): Promise<OutboxOp[]> => team?.outbox.ops(id) ?? Promise.resolve([]),
    enabled: team !== null,
  });
  // A draft belongs to the version it was typed on: an office edit (new version) shows the office's memo again.
  const [draft, setDraft] = useState<{ version: number; text: string } | null>(null);
  /** Queues the action (sent at once when there is signal) and shows it as pending until the server acks it. */
  const [queueing, setQueueing] = useState(false);
  const act = async (op: OutboxOp) => {
    setQueueing(true); // one tap, one op: a second tap before the queue shows it would be a stale repeat
    try {
      await team?.act(op);
      await queryClient.invalidateQueries({ queryKey: teamKeys.job(id) });
    } finally {
      setQueueing(false);
    }
  };
  const [code, setCode] = useState<Code | null>(null);
  // The dialog keeps its text while it fades out, instead of flipping to "none" on close.
  const shownCode = useHeld(code);
  const [busy, setBusy] = useState(false);

  const showCode = async () => {
    setBusy(true);
    try {
      const r = await teamEntryCode(api, id);
      setCode({ value: r.entry_code, problem: null });
    } catch (e) {
      setCode({ value: null, problem: error(e) });
    } finally {
      setBusy(false);
    }
  };

  const back = (
    <GlassButton accessibilityLabel={t('back')} onPress={() => router.back()}>
      <MaterialIcons name="arrow-back" size={26} color={light.ink} />
    </GlassButton>
  );
  const job = q.data;
  const address = job ? addressLine(job) : null;
  const notes = job ? notesLines(job) : [];
  const dial = (scheme: 'tel' | 'sms') => () => void Linking.openURL(dialUrl(scheme, job?.customer_phone ?? ''));
  const ops = queued.data ?? [];
  const shown = job ? shownProgress(job, ops) : { step: null, pending: false };
  const step = job && team ? nextStep(job, ops) : null;
  const saved = job?.team_memo ?? '';
  const memoText = draft && draft.version === (job?.version ?? 0) ? draft.text : saved;
  return (
    <TeamScreen title={job?.number ?? ''} left={back} onRefresh={() => void q.refetch()} refreshing={q.isRefetching}>
      {q.isPending ? (
        <Busy />
      ) : !job ? (
        <FadeIn>
          <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />
        </FadeIn>
      ) : (
        <FadeIn style={s.stack}>
          <OfflineBanner />
          {/* The tapped 작업 card grows into this one (web matched geometry, flowTo on the list). */}
          <Card style={flowName(`job-${job.id}`)}>
            <View style={s.row}>
              <T variant="title">{service(job.service_code)}</T>
              <StatusPill tone={statusTone(job.status)} label={t(jobPillKey(job))} />
            </View>
            <T>{t('tmJobAt', { date: job.visit_date, hour: job.start_hour })}</T>
            {job.minutes ? (
              <FadeIn>
                <T color={light.inkSoft}>{duration(job.minutes)}</T>
              </FadeIn>
            ) : null}
            <T color={light.inkSoft}>{job.balance_paid ? t('tmBalancePaid') : t('tmBalanceDue')}</T>
          </Card>
          <Card>
            <T variant="label" color={light.inkMuted}>
              {t('tmCustomer')}
            </T>
            <T variant="titleSmall">{job.customer_name}</T>
            {job.customer_open && job.customer_phone ? (
              <FadeIn style={s.row}>
                <View style={s.grow}>
                  <SoftButton label={t('tmCall')} onPress={dial('tel')} />
                </View>
                <View style={s.grow}>
                  <SoftButton label={t('tmSms')} onPress={dial('sms')} />
                </View>
              </FadeIn>
            ) : null}
            {job.customer_open ? null : (
              <FadeIn>
                <T color={light.inkMuted}>{t('tmCustomerHidden')}</T>
              </FadeIn>
            )}
          </Card>
          {address ? (
            <FadeIn>
              <Card>
                <T variant="label" color={light.inkMuted}>
                  {t('tmAddress')}
                </T>
                <T selectable>{address}</T>
              </Card>
            </FadeIn>
          ) : null}
          {notes.length > 0 ? (
            <FadeIn>
              <Card>
                <T variant="label" color={light.inkMuted}>
                  {t('tmNotes')}
                </T>
                {notes.map((line, i) => (
                  <T key={i}>{line}</T>
                ))}
              </Card>
            </FadeIn>
          ) : null}
          {shown.step ? (
            <Card>
              <T variant="label" color={light.inkMuted}>
                {t('tmProgress')}
              </T>
              <T variant="titleSmall">{t(progressKey(shown.step))}</T>
              {shown.pending ? <T color={light.inkMuted}>{t('tmPending')}</T> : null}
            </Card>
          ) : null}
          {step ? (
            <BigButton
              label={t(step === 'arrive' ? 'tmArrive' : 'tmStart')}
              onPress={() => void act(stepOp(job.id, step))}
              busy={queueing}
            />
          ) : null}
          {team ? (
            <Card>
              <T variant="label" color={light.inkMuted}>
                {t('tmMemo')}
              </T>
              <Field
                accessibilityLabel={t('tmMemo')}
                value={memoText}
                onChangeText={(text) => setDraft({ version: job.version ?? 0, text })}
                multiline
                maxLength={MEMO_MAX}
              />
              <SoftButton
                label={t('tmMemoSave')}
                disabled={memoText === saved || queueing}
                onPress={() => void act(memoOp(job.id, memoText, job.version ?? 0))}
              />
            </Card>
          ) : null}
          {job.status === 2 || job.status === 3 ? (
            <SoftButton
              label={t('tmFieldOpen')}
              onPress={() => router.push({ pathname: '/job/field/[id]', params: { id } })}
            />
          ) : null}
          {job.customer_open && job.entry_code_set ? (
            <FadeIn>
              <BigButton label={t('tmEntryCode')} onPress={() => void showCode()} busy={busy} />
            </FadeIn>
          ) : null}
        </FadeIn>
      )}
      <GlassDialog
        visible={code !== null}
        title={t('tmEntryCodeTitle')}
        confirmLabel={t('tmClose')}
        onConfirm={() => setCode(null)}
        onCancel={() => setCode(null)}
      >
        <T variant="headline" selectable>
          {shownCode?.problem ?? shownCode?.value ?? t('tmEntryCodeNone')}
        </T>
      </GlassDialog>
    </TeamScreen>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.lg },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.sm },
  grow: { flex: 1 },
});

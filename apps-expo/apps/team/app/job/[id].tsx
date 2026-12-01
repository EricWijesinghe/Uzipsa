import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { Linking, StyleSheet, View } from 'react-native';

import { teamEntryCode, teamJob, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ErrorRetry, light, space, StatusPill } from '@uzipsa/ui';
import { GlassButton, GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { addressLine, dialUrl, notesLines, statusKey, statusTone } from '../../src/jobs';
import { BigButton, Busy, Card, FadeIn, SoftButton, T, TeamScreen } from '../../src/kit';

type Code = { value: string | null; problem: string | null };

/**
 * One job. Call and text buttons and the address show only while the server opens the customer; the door code is
 * fetched on demand on the visit day and lives in this screen's state only (never cached).
 */
export default function JobDetail() {
  const api = useApi();
  const router = useRouter();
  const { id = '' } = useLocalSearchParams<{ id: string }>();
  const { t, service, duration, error } = useT();
  const q = useQuery({ queryKey: teamKeys.job(id), queryFn: () => teamJob(api, id) });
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
          <Card>
            <View style={s.row}>
              <T variant="title">{service(job.service_code)}</T>
              <StatusPill tone={statusTone(job.status)} label={t(statusKey(job.status))} />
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
        cancelLabel={t('tmCancel')}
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

import { useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { Linking, StyleSheet, View } from 'react-native';

import { queryKeys, saveNotes, useApi, type Booking } from '@uzipsa/api';
import { isActive, v1Stage } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import {
  Field,
  InfoRow,
  ListRow,
  PrimaryButton,
  SecondaryButton,
  TextButton,
  Txt,
  light,
  radii,
  space,
  useToast,
} from '@uzipsa/ui';

import { useBooking, useServices } from '../../src/api';
import { BookingIntake, BookingTimeline } from '../../src/booking-extras';
import { useCancel } from '../../src/cancel';
import { useOpenChat } from '../../src/chat';
import { addressLine, requestStep, whenLabel } from '../../src/flow';
import { useReview } from '../../src/review';
import { Loading, Screen, Section, StageChip, Steps } from '../../src/screen';

const NOTE_MAX = 300;

/**
 * 예약 상세 (c13, c20, c22): status, the visit (희망 until staff set it), steps without a team step, paid amount,
 * address, notes for the team, the review prompt once done, chat and cancel. No reschedule in Version 1.
 */
export default function BookingDetail() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t, lang, won, service } = useT();
  const booking = useBooking(id);
  const needsPrep = useServices().data?.find((s) => s.code === booking.data?.service_code)?.needs_preparation;
  const openChat = useOpenChat();
  const cancel = useCancel(id, () => undefined);
  const review = useReview(id);
  const b = booking.data;
  if (!b) {
    return (
      <Screen title={t('detailTitle')}>
        <Loading error={booking.error} onRetry={() => void booking.refetch()} />
      </Screen>
    );
  }
  const stage = v1Stage(b);
  const paid = b.paid_amount ?? (stage === 'paid' || stage === 'done' ? b.deposit : null);
  return (
    <Screen
      title={t('detailTitle')}
      onRefresh={() => void booking.refetch()}
      refreshing={booking.isRefetching}
      footer={
        <>
          <PrimaryButton label={t('askTeam')} onPress={() => void openChat(b.service_code, b.id, b.thread_id)} />
          {isActive(b) ? (
            <SecondaryButton label={t('cancelBooking')} onPress={() => void cancel.open()} disabled={cancel.busy} />
          ) : null}
        </>
      }
    >
      <View style={s.head}>
        <StageChip booking={b} />
        <Txt variant="headline">{service(b.service_code)}</Txt>
        <Txt variant="title">{whenLabel(b, t, lang)}</Txt>
      </View>
      {stage === 'cancelled' ? (
        <Txt color={light.danger}>{t('cancelled')}</Txt>
      ) : (
        <Steps current={requestStep(b.status)} />
      )}
      {stage === 'done' && !b.reviewed ? (
        <View style={s.sun}>
          <Txt weight="700">{t('reviewTitle')}</Txt>
          <TextButton label={t('reviewSubmit')} onPress={review.open} />
        </View>
      ) : null}
      <View style={s.card}>
        {stage === 'consult' ? <Txt weight="700">{t('waitingQuote')}</Txt> : null}
        {stage === 'consult' && b.estimate != null ? <InfoRow label={t('estimate')} value={won(b.estimate)} /> : null}
        {stage === 'requested' && b.final_price != null ? (
          <InfoRow label={t('payQuoteAmount')} value={won(b.final_price)} strong />
        ) : null}
        {paid != null ? <InfoRow label={t('dfSummaryPaid')} value={won(paid)} strong /> : null}
        {addressLine(b) ? <InfoRow label={t('dfSummaryAddress')} value={addressLine(b)} /> : null}
      </View>
      {needsPrep && isActive(b) ? (
        <Section title={t('prepTitle')}>
          <Txt variant="small" color={light.inkMuted}>
            {t('prepBody')}
          </Txt>
        </Section>
      ) : null}
      <BookingTimeline bookingId={b.id} />
      <BookingIntake bookingId={b.id} />
      {isActive(b) ? <VisitNotes booking={b} /> : null}
      {stage === 'paid' ? (
        <Section title={t('safetyEmergency')}>
          <ListRow title={t('emergencyPolice')} onPress={() => void Linking.openURL('tel:112')} />
          <ListRow title={t('emergencyFire')} onPress={() => void Linking.openURL('tel:119')} />
        </Section>
      ) : null}
      {cancel.ui}
      {review.ui}
    </Screen>
  );
}

const noteText = (b: Booking, key: string) => {
  const v = (b.visit_notes as Record<string, unknown> | undefined)?.[key];
  return typeof v === 'string' ? v : '';
};

/** 방문 요청사항: how to get in, parking, anything else; saved together. */
function VisitNotes({ booking }: { booking: Booking }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [entry, setEntry] = useState(() => noteText(booking, 'entry'));
  const [parking, setParking] = useState(() => noteText(booking, 'parking'));
  const [other, setOther] = useState(() => noteText(booking, 'other'));
  const [busy, setBusy] = useState(false);
  const save = async () => {
    setBusy(true);
    try {
      await saveNotes(api, booking.id, { entry: entry.trim(), parking: parking.trim(), other: other.trim() });
      void queryClient.invalidateQueries({ queryKey: queryKeys.booking(booking.id) });
      toast(t('notesSaved'));
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  const field = (label: string, value: string, set: (v: string) => void) => (
    <Field value={value} onChangeText={set} placeholder={label} accessibilityLabel={label} maxLength={NOTE_MAX} />
  );
  return (
    <Section title={t('visitNotes')}>
      {field(t('notesEntry'), entry, setEntry)}
      {field(t('notesParking'), parking, setParking)}
      {field(t('notesOther'), other, setOther)}
      <SecondaryButton label={t('save')} onPress={() => void save()} disabled={busy} />
    </Section>
  );
}

const s = StyleSheet.create({
  head: { gap: space.sm, alignItems: 'flex-start' },
  card: { borderWidth: 1, borderColor: light.line, borderRadius: radii.card, padding: space.lg, gap: space.sm },
  sun: { backgroundColor: light.sunTint, borderRadius: radii.card, padding: space.lg, gap: space.xs },
});

import { useLocalSearchParams, useRouter } from 'expo-router';
import { StyleSheet, View } from 'react-native';

import { isActive, v1Stage } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { InfoRow, PrimaryButton, SecondaryButton, TextButton, Txt, light, radii, space } from '@uzipsa/ui';

import { useBooking } from '../../src/api';
import { useCancel } from '../../src/cancel';
import { useOpenChat } from '../../src/chat';
import { addressLine, requestStep, whenLabel } from '../../src/flow';
import { Loading, Screen, StageChip, Steps } from '../../src/screen';

/**
 * Request status: three steps (requested, confirmed by payment, done), the estimate or the sent price, and the chat
 * where the payment request card is (the only place payment starts, c15).
 */
export default function RequestStatus() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t, lang, won, service } = useT();
  const router = useRouter();
  const booking = useBooking(id);
  const openChat = useOpenChat();
  const cancel = useCancel(id, () => router.back());
  const b = booking.data;
  if (!b) {
    return (
      <Screen title={t('detailTitle')}>
        <Loading error={booking.error} onRetry={() => void booking.refetch()} />
      </Screen>
    );
  }
  const stage = v1Stage(b);
  return (
    <Screen
      title={service(b.service_code)}
      onRefresh={() => void booking.refetch()}
      refreshing={booking.isRefetching}
      footer={
        <PrimaryButton label={t('dfViewChat')} onPress={() => void openChat(b.service_code, b.id, b.thread_id)} />
      }
    >
      <View style={s.head}>
        <StageChip booking={b} />
        <Txt variant="title">{whenLabel(b, t, lang)}</Txt>
      </View>
      <Steps current={requestStep(b.status)} />
      <View style={s.card}>
        {stage === 'consult' ? (
          <>
            <Txt weight="700">{t('waitingQuote')}</Txt>
            {b.estimate != null ? <InfoRow label={t('estimate')} value={won(b.estimate)} /> : null}
            <Txt variant="small" color={light.inkMuted}>
              {t('dfStatusNote')}
            </Txt>
          </>
        ) : null}
        {stage === 'requested' && b.final_price != null ? (
          <>
            <InfoRow label={t('payQuoteAmount')} value={won(b.final_price)} strong />
            <Txt variant="small" color={light.inkMuted}>
              {t('quotePayFullLine')}
            </Txt>
          </>
        ) : null}
        {addressLine(b) ? <InfoRow label={t('dfSummaryAddress')} value={addressLine(b)} /> : null}
      </View>
      <SecondaryButton label={t('detailTitle')} onPress={() => router.push(`/booking/${b.id}`)} />
      {isActive(b) ? (
        <TextButton
          label={t('cancelBooking')}
          onPress={() => void cancel.open()}
          disabled={cancel.busy}
          color={light.inkSoft}
        />
      ) : null}
      {cancel.ui}
    </Screen>
  );
}

const s = StyleSheet.create({
  head: { gap: space.sm, alignItems: 'flex-start' },
  card: { borderWidth: 1, borderColor: light.line, borderRadius: radii.card, padding: space.lg, gap: space.sm },
});

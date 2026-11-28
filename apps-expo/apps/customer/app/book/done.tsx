import { useLocalSearchParams, useRouter } from 'expo-router';
import { StyleSheet, View } from 'react-native';

import { useT } from '@uzipsa/i18n';
import { Icon, InfoRow, PrimaryButton, SecondaryButton, Txt, light, radii, space } from '@uzipsa/ui';

import { useBooking } from '../../src/api';
import { addressLine, whenLabel } from '../../src/flow';
import { Screen } from '../../src/screen';

/** 상담 요청 접수 (c12): a still check mark, the request summary, home or the request. */
export default function Done() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t, lang, service } = useT();
  const router = useRouter();
  const booking = useBooking(id).data;
  return (
    <Screen
      footer={
        <View style={s.actions}>
          <View style={s.grow}>
            <SecondaryButton label={t('goHome')} onPress={() => router.replace('/')} />
          </View>
          <View style={s.grow}>
            <PrimaryButton label={t('viewBooking')} onPress={() => router.replace(`/request/${id}`)} />
          </View>
        </View>
      }
    >
      <View style={s.head}>
        <Icon id="confirm_check" size={112} />
        <Txt variant="headline" style={s.center}>
          {t('doneQuoteTitle')}
        </Txt>
        <Txt color={light.inkSoft} style={s.center}>
          {t('doneQuoteBody')}
        </Txt>
      </View>
      {booking ? (
        <View style={s.card}>
          <InfoRow label={t('dfSummaryService')} value={service(booking.service_code)} />
          <InfoRow label={t('dfSummaryWhen')} value={whenLabel(booking, t, lang)} />
          {addressLine(booking) ? <InfoRow label={t('dfSummaryAddress')} value={addressLine(booking)} /> : null}
        </View>
      ) : null}
    </Screen>
  );
}

const s = StyleSheet.create({
  head: { alignItems: 'center', gap: space.md, paddingVertical: space.xl },
  center: { textAlign: 'center' },
  card: { borderWidth: 1, borderColor: light.line, borderRadius: radii.card, padding: space.lg, gap: space.sm },
  actions: { flexDirection: 'row', gap: space.sm, alignItems: 'center' },
  grow: { flex: 1 },
});

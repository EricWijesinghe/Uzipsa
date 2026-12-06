import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { StyleSheet, View } from 'react-native';

import { dateLabel } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Icon, PrimaryButton, SecondaryButton, Txt, light, space } from '@uzipsa/ui';

import { useBooking } from '../../src/api';
import { hourWindow } from '../../src/flow';
import { Screen } from '../../src/screen';

const LABEL_WIDTH = 88;

/** 상담 요청 접수 (c12): a still check mark, the request between two hairlines, home or the request (c13). */
export default function Done() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const { t, lang, service, duration } = useT();
  const router = useRouter();
  const booking = useBooking(id).data;
  const minutes = booking?.minutes ?? 0;
  const road = (booking?.address as { road_address?: unknown } | undefined)?.road_address;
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
        <Icon id="confirm_check" size={96} />
        <Txt variant="headline" style={s.center}>
          {t('doneQuoteTitle')}
        </Txt>
        <Txt color={light.inkSoft} style={s.center}>
          {t('doneQuoteBody')}
        </Txt>
      </View>
      {booking ? (
        <View style={s.summary}>
          <Pair
            label={t('dfSummaryService')}
            value={
              minutes > 0
                ? `${service(booking.service_code)} (${t('about', { value: duration(minutes) })})`
                : service(booking.service_code)
            }
          />
          <Pair
            label={t('doneWishWhen')}
            value={`${dateLabel(booking.visit_date, lang)} ${hourWindow(booking.start_hour, lang)}`}
          />
          {typeof road === 'string' && road ? <Pair label={t('dfSummaryAddress')} value={road} /> : null}
        </View>
      ) : null}
    </Screen>
  );
}

function Pair({ label, value }: { label: string; value: string }) {
  return (
    <View style={s.pair}>
      <Txt variant="small" color={light.inkMuted} style={s.label}>
        {label}
      </Txt>
      <Txt weight="700" style={s.grow}>
        {value}
      </Txt>
    </View>
  );
}

const s = StyleSheet.create({
  head: { alignItems: 'center', gap: space.md, paddingTop: space.xl },
  center: { textAlign: 'center' },
  summary: {
    marginTop: space.xs,
    paddingVertical: space.lg,
    gap: space.sm,
    borderTopWidth: 1,
    borderBottomWidth: 1,
    borderColor: light.line,
  },
  pair: { flexDirection: 'row', gap: space.md, alignItems: 'baseline' },
  label: { width: LABEL_WIDTH },
  actions: { flexDirection: 'row', gap: space.sm, alignItems: 'center' },
  grow: { flex: 1 },
});

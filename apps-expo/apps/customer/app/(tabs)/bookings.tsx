import { useRouter } from 'expo-router';
import { ScrollView, StyleSheet, View } from 'react-native';

import { useT, type MessageKey } from '@uzipsa/i18n';
import { PrimaryButton, Txt, light, space } from '@uzipsa/ui';

import { SignInGate } from '../../src/gate';

/** Version 1 order (c02): consultation first, payment confirms. */
const STEPS: readonly [MessageKey, MessageKey][] = [
  ['guestFlowQuote', 'guestFlowQuoteBody'],
  ['guestFlowPrice', 'guestFlowPriceBody'],
  ['guestFlowConfirm', 'guestFlowConfirmBody'],
  ['guestFlowVisit', 'guestFlowVisitBody'],
  ['guestFlowDone', 'guestFlowDoneBody'],
];

export default function Bookings() {
  const { t } = useT();
  return <SignInGate title={t('tabBookings')} reason="account" guest={<GuestSteps />} />;
}

/** 내 예약 for a guest (c02): how a booking goes, and the way to start one. Reads no account data. */
function GuestSteps() {
  const { t } = useT();
  const router = useRouter();
  return (
    <ScrollView contentContainerStyle={s.body}>
      <Txt variant="title">{t('guestFlowTitle')}</Txt>
      {STEPS.map(([title, body], i) => (
        <View key={title} style={s.step}>
          <View style={s.dot}>
            <Txt variant="label">{String(i + 1)}</Txt>
          </View>
          <View style={s.text}>
            <Txt variant="titleSmall">{t(title)}</Txt>
            <Txt variant="small" color={light.inkSoft}>
              {t(body)}
            </Txt>
          </View>
        </View>
      ))}
      <PrimaryButton label={t('guestFirstQuoteCta')} onPress={() => router.navigate('/')} />
    </ScrollView>
  );
}

const DOT = 28;

const s = StyleSheet.create({
  body: { paddingHorizontal: space.gutter, paddingBottom: space.gutter, gap: space.md },
  step: { flexDirection: 'row', gap: space.md, alignItems: 'flex-start' },
  dot: {
    width: DOT,
    height: DOT,
    borderRadius: DOT / 2,
    backgroundColor: light.primaryTint,
    alignItems: 'center',
    justifyContent: 'center',
  },
  text: { flex: 1, gap: space.xs },
});

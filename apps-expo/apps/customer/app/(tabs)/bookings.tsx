import { useRouter } from 'expo-router';
import { useState } from 'react';
import { RefreshControl, ScrollView, StyleSheet, View } from 'react-native';

import { seoulDate, shiftMonth } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, ListRow, MonthCalendar, PrimaryButton, SecondaryButton, TextButton, Txt, space } from '@uzipsa/ui';

import { useBookings } from '../../src/api';
import { useFeatures } from '../../src/booking-extras';
import { bookingPath, paidDays, whenLabel } from '../../src/flow';
import { SignInGate } from '../../src/gate';
import { NumberedSteps } from '../../src/design-rows';
import { Loading, StageChip } from '../../src/screen';

/** Version 1 order (c02): consultation first, payment confirms. */
const STEPS: readonly [MessageKey, MessageKey][] = [
  ['guestStep1', 'guestStep1Body'],
  ['guestStep2', 'guestStep2Body'],
  ['guestStep3', 'guestStep3Body'],
  ['guestStep4', 'guestStep4Body'],
  ['guestStep5', 'guestStep5Body'],
];

export default function Bookings() {
  const { t } = useT();
  return (
    <SignInGate title={t('tabBookings')} guest={<GuestSteps />}>
      <MemberBookings />
    </SignInGate>
  );
}

/**
 * 내 예약 (c25): a month calendar with dots for paid visits only (an unpaid request has no real date yet), and the
 * list with the V1 status names. Picking a day narrows the list to it.
 */
function MemberBookings() {
  const { t, lang, service, monthTitle } = useT();
  const router = useRouter();
  const bookings = useBookings();
  const findOld = useFeatures().alias_lookup === true;
  const today = seoulDate();
  const [month, setMonth] = useState(() => ({ year: Number(today.slice(0, 4)), month: Number(today.slice(5, 7)) }));
  const [day, setDay] = useState<string | null>(null);
  const all = bookings.data ?? [];
  const shown = day ? all.filter((b) => b.visit_date === day && b.status >= 1) : all;
  return (
    <ScrollView
      contentContainerStyle={s.body}
      refreshControl={<RefreshControl refreshing={bookings.isRefetching} onRefresh={() => void bookings.refetch()} />}
    >
      <MonthCalendar
        year={month.year}
        month={month.month}
        today={today}
        selected={day}
        counts={paidDays(all)}
        lang={lang}
        labels={{
          title: monthTitle(month.year, month.month),
          prev: t('calPrevMonth'),
          next: t('calNextMonth'),
          count: (date, count) => t('calCount', { date, count }),
        }}
        onSelect={(d) => setDay(day === d ? null : d)}
        onMonth={(by) => setMonth((m) => shiftMonth(m.year, m.month, by))}
      />
      {bookings.data === undefined ? (
        <Loading error={bookings.error} onRetry={() => void bookings.refetch()} />
      ) : shown.length === 0 ? (
        <EmptyState message={day ? t('bookingsEmptyDay') : t('bookingsEmpty')} />
      ) : null}
      {shown.map((b) => (
        <ListRow
          key={b.id}
          title={service(b.service_code)}
          subtitle={whenLabel(b, t, lang)}
          trailing={<StageChip booking={b} />}
          onPress={() => router.push(bookingPath(b))}
        />
      ))}
      {bookings.hasNextPage ? (
        <SecondaryButton label={t('audLoadMore')} onPress={() => void bookings.fetchNextPage()} />
      ) : null}
      {findOld ? <TextButton label={t('cxFindLink')} onPress={() => router.push('/find-booking')} /> : null}
    </ScrollView>
  );
}

/** 내 예약 for a guest (c02): how a booking goes, and the way to start one. Reads no account data. */
function GuestSteps() {
  const { t } = useT();
  const router = useRouter();
  return (
    <>
      <ScrollView contentContainerStyle={s.guest}>
        <Txt variant="titleSmall" weight="700">
          {t('guestStepsTitle')}
        </Txt>
        <NumberedSteps steps={STEPS.map(([title, body]) => ({ title: t(title), body: t(body) }))} />
      </ScrollView>
      <View style={s.footer}>
        <PrimaryButton label={t('guestFirstQuoteCta')} onPress={() => router.navigate('/')} />
      </View>
    </>
  );
}

const s = StyleSheet.create({
  body: { paddingHorizontal: space.gutter, paddingBottom: space.gutter, gap: space.md },
  guest: { paddingHorizontal: space.gutter, paddingVertical: space.xl, gap: space.lg },
  footer: { padding: space.gutter },
});

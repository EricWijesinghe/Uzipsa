import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { Pressable, RefreshControl, ScrollView, StyleSheet, View } from 'react-native';

import type { Booking } from '@uzipsa/api';
import { addDays, dateLabel, hourLabel, isActive, seoulDate, serviceIcon, shiftMonth, v1Stage } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, Hairline, Icon, PrimaryButton, SecondaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';
import { FlowIn, FlowPressable, flowTo, pressScale, TAB_BAR_SPACE } from '@uzipsa/ui/src/glass';

import { useBookings, useServices } from '../../src/api';
import { useFeatures } from '../../src/booking-extras';
import { useOpenChat } from '../../src/chat';
import { SmallButton } from '../../src/chat-parts';
import { bookingPath, hourRange, paidDays } from '../../src/flow';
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
    <SignInGate title={t('tabBookings')} guest={<GuestSteps />} memberHeader>
      <MemberBookings />
    </SignInGate>
  );
}

/** "희망 11월 25일 (수) 오전" until the visit is paid, then "11월 27일 (금) 오전 9시~10시" (c25). */
function rowWhen(b: Booking, t: (k: MessageKey) => string, lang: 'ko' | 'en'): string {
  const stage = v1Stage(b);
  // The day never breaks inside ("Sun, Dec / 13"); English puts a comma between the day and the hours.
  const day = dateLabel(b.visit_date, lang).replace(/ /g, '\u00a0');
  const gap = lang === 'en' ? ', ' : ' ';
  if (stage === 'consult' || stage === 'requested')
    return `${t('bkWished')} ${day}${gap}${hourLabel(b.start_hour, lang)}`;
  return `${day}${gap}${hourRange(b.start_hour, typeof b.minutes === 'number' ? b.minutes : null, lang)}`;
}

/**
 * 내 예약 (c25): the month with a dot under each paid visit only (an unpaid request has no real date yet), today in
 * bold brand, the picked day ringed (today at first) with its visits under the calendar, then 다가오는 예약 with the
 * four status names. A payment request opens its chat (the card is there); others open their detail.
 */
function MemberBookings() {
  const { t, lang, service, monthTitle } = useT();
  const router = useRouter();
  const openChat = useOpenChat();
  const bookings = useBookings();
  const catalog = useServices().data ?? [];
  const findOld = useFeatures().alias_lookup === true;
  const today = seoulDate();
  const [month, setMonth] = useState(() => ({ year: Number(today.slice(0, 4)), month: Number(today.slice(5, 7)) }));
  const [day, setDay] = useState(today);
  const all = bookings.data ?? [];
  const dots = paidDays(all);
  const onDay = all.filter((b) => b.visit_date === day && b.status >= 1);
  const upcoming = all
    .filter(isActive)
    .sort((a, b) => (a.visit_date < b.visit_date ? -1 : a.visit_date > b.visit_date ? 1 : a.start_hour - b.start_hour));
  const pick = (d: string) => {
    setDay(d);
    setMonth({ year: Number(d.slice(0, 4)), month: Number(d.slice(5, 7)) });
  };
  const open = (b: Booking) =>
    v1Stage(b) === 'requested'
      ? void openChat(b.service_code, b.id, b.thread_id)
      : flowTo(() => router.push(bookingPath(b)));
  // Rows rise in one after another and give way under the finger.
  const row = (b: Booking, i: number) => (
    <FlowIn key={b.id} index={i}>
      <FlowPressable accessibilityRole="button" scale={pressScale.card} onPress={() => open(b)} style={s.row}>
        <Icon id={serviceIcon(catalog.find((x) => x.code === b.service_code) ?? { code: b.service_code })} size={40} />
        <View style={s.grow}>
          <Txt weight="700">{rowWhen(b, t, lang)}</Txt>
          <Txt variant="small" color={light.inkMuted}>{`${service(b.service_code)} ›`}</Txt>
        </View>
        <StageChip booking={b} />
      </FlowPressable>
    </FlowIn>
  );
  return (
    <ScrollView
      contentContainerStyle={s.member}
      refreshControl={<RefreshControl refreshing={bookings.isRefetching} onRefresh={() => void bookings.refetch()} />}
    >
      <View style={s.monthBar}>
        <Txt variant="headline" accessibilityRole="header" style={s.grow}>
          {monthTitle(month.year, month.month)}
        </Txt>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={t('calPrevMonth')}
          onPress={() => setMonth((m) => shiftMonth(m.year, m.month, -1))}
          style={s.chevron}
        >
          <MaterialIcons name="chevron-left" size={24} color={light.ink} />
        </Pressable>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={t('calNextMonth')}
          onPress={() => setMonth((m) => shiftMonth(m.year, m.month, 1))}
          style={s.chevron}
        >
          <MaterialIcons name="chevron-right" size={24} color={light.ink} />
        </Pressable>
        <SmallButton label={t('today')} onPress={() => pick(today)} />
      </View>
      <DotCalendar year={month.year} month={month.month} today={today} selected={day} dots={dots} onSelect={pick} />
      <Hairline />
      {bookings.data === undefined ? (
        <Loading error={bookings.error} onRetry={() => void bookings.refetch()} />
      ) : onDay.length === 0 ? (
        <Txt variant="small" color={light.inkMuted} style={s.dayEmpty}>
          {day === today ? t('bookingsEmptyToday') : t('bookingsEmptyDay')}
        </Txt>
      ) : (
        <View style={s.section}>{onDay.map(row)}</View>
      )}
      {bookings.data !== undefined ? (
        <View style={s.section}>
          <Txt variant="titleSmall" weight="700" accessibilityRole="header" style={s.sectionHead}>
            {t('bookingsUpcoming')}
          </Txt>
          {upcoming.length === 0 ? <EmptyState message={t('bookingsEmpty')} /> : upcoming.map(row)}
        </View>
      ) : null}
      {bookings.hasNextPage ? (
        <SecondaryButton label={t('audLoadMore')} onPress={() => void bookings.fetchNextPage()} />
      ) : null}
      {findOld ? (
        <View style={s.gutter}>
          <TextButton label={t('cxFindLink')} onPress={() => router.push('/find-booking')} />
        </View>
      ) : null}
    </ScrollView>
  );
}

/** Month grid as drawn in c25: neighbouring months' days faint, a 5 pt dot under paid days, today bold brand. */
function DotCalendar({
  year,
  month,
  today,
  selected,
  dots,
  onSelect,
}: {
  year: number;
  month: number;
  today: string;
  selected: string;
  dots: Readonly<Record<string, number>>;
  onSelect: (day: string) => void;
}) {
  const { t, lang } = useT();
  const first = `${year}-${String(month).padStart(2, '0')}-01`;
  const start = addDays(first, -weekdayOf(first));
  const weeks = Math.ceil((weekdayOf(first) + daysIn(year, month)) / 7);
  const names = Array.from({ length: 7 }, (_, i) =>
    new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', { weekday: 'narrow', timeZone: 'UTC' }).format(
      Date.parse(`${addDays(start, i)}T00:00:00Z`),
    ),
  );
  return (
    <View style={s.cal}>
      <View style={s.week}>
        {names.map((n, i) => (
          <Txt key={i} color={light.inkMuted} style={s.weekday}>
            {n}
          </Txt>
        ))}
      </View>
      {Array.from({ length: weeks }, (_, w) => (
        <View key={w} style={s.week}>
          {Array.from({ length: 7 }, (_, i) => {
            const d = addDays(start, w * 7 + i);
            const out = d.slice(0, 7) !== first.slice(0, 7);
            const n = dots[d] ?? 0;
            return (
              <Pressable
                key={d}
                accessibilityRole="button"
                accessibilityState={{ selected: d === selected }}
                accessibilityLabel={t('calCount', { date: d, count: n })}
                onPress={() => onSelect(d)}
                style={s.cell}
              >
                <View style={[s.num, d === selected ? s.sel : null]}>
                  <Txt
                    weight={d === today ? '800' : out ? '400' : '600'}
                    color={d === today ? light.brand : out ? light.inkMuted : light.ink}
                    style={s.numText}
                  >
                    {String(Number(d.slice(8)))}
                  </Txt>
                </View>
                <View style={[s.dot, !out && n > 0 ? s.dotOn : null]} />
              </Pressable>
            );
          })}
        </View>
      ))}
    </View>
  );
}

const daysIn = (year: number, month: number) => new Date(Date.UTC(year, month, 0)).getUTCDate();
const weekdayOf = (ymd: string) => new Date(`${ymd}T00:00:00Z`).getUTCDay();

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

const DAY = 34;
const MARK = 5;

const s = StyleSheet.create({
  body: { paddingHorizontal: space.gutter, paddingBottom: space.gutter, gap: space.md },
  member: { paddingBottom: TAB_BAR_SPACE },
  // The text button's own padding is 8: the link starts on the 20 px gutter like everything above it.
  gutter: { paddingHorizontal: space.gutter - space.sm, alignItems: 'flex-start' },
  guest: { paddingHorizontal: space.gutter, paddingVertical: space.xl, gap: space.lg },
  // The floating tab bar covers the bottom: the button sits above it.
  footer: { padding: space.gutter, paddingBottom: TAB_BAR_SPACE },
  grow: { flex: 1 },
  monthBar: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.xs,
    paddingTop: space.md,
    paddingHorizontal: space.gutter,
    paddingBottom: space.sm,
  },
  chevron: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  cal: { paddingHorizontal: space.gutter, paddingBottom: space.sm },
  week: { flexDirection: 'row' },
  weekday: { flex: 1, textAlign: 'center', fontSize: 12, lineHeight: 17, paddingVertical: 6 },
  cell: { flex: 1, height: 46, alignItems: 'center', justifyContent: 'center', gap: 3 },
  num: { minWidth: DAY, height: DAY - 8, alignItems: 'center', justifyContent: 'center' },
  sel: {
    width: DAY,
    height: DAY,
    marginVertical: -4,
    borderRadius: DAY / 2,
    borderWidth: 1.5,
    borderColor: light.brand,
  },
  numText: { fontSize: 16, lineHeight: 22, textAlign: 'center' },
  dot: { width: MARK, height: MARK, borderRadius: MARK / 2 },
  dotOn: { backgroundColor: light.brand },
  dayEmpty: { textAlign: 'center', paddingTop: 14, paddingHorizontal: space.gutter },
  section: { paddingHorizontal: space.gutter, paddingTop: space.md },
  sectionHead: { paddingBottom: space.xs },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingVertical: space.md,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
});

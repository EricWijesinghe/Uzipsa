import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import type { Slot } from '@uzipsa/api';
import { dateLabel, hourLabel, seoulDate, shiftMonth } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { BottomSheet, FilterChips, MonthCalendar, PrimaryButton, Txt, light, space } from '@uzipsa/ui';

import { firstWishDay, lastWishDay } from './flow';

/** 희망 날짜 고르기 (c09a): the month grid from tomorrow; the button names the picked day and takes it back to c09. */
export function DaySheet({
  day,
  onClose,
  onPick,
}: {
  day: string;
  onClose: () => void;
  onPick: (day: string) => void;
}) {
  const { t, lang, monthTitle } = useT();
  const first = firstWishDay();
  const last = lastWishDay();
  const [pick, setPick] = useState(day);
  const [month, setMonth] = useState(() => ({ year: Number(day.slice(0, 4)), month: Number(day.slice(5, 7)) }));
  return (
    <BottomSheet visible title={t('wishDay')} onClose={onClose} closeLabel={t('close')}>
      <View style={s.body}>
        <MonthCalendar
          year={month.year}
          month={month.month}
          today={seoulDate()}
          selected={pick}
          lang={lang}
          labels={{
            title: monthTitle(month.year, month.month),
            prev: t('calPrevMonth'),
            next: t('calNextMonth'),
            count: (date) => date,
          }}
          isDisabled={(d) => d < first || d > last}
          onSelect={setPick}
          onMonth={(by) => setMonth((m) => shiftMonth(m.year, m.month, by))}
        />
        <Txt variant="small" color={light.inkMuted}>
          {t('wishDayFrom')}
        </Txt>
        <PrimaryButton label={t('wishPick', { value: dateLabel(pick, lang) })} onPress={() => onPick(pick)} />
      </View>
    </BottomSheet>
  );
}

/**
 * 희망 시간 고르기 (c09b): the open start hours as chips under 오전 / 오후 (quote services: their morning and
 * afternoon visits), the latest start for the service's length, and the button naming the pick.
 */
export function HourSheet({
  day,
  slots,
  current,
  quote,
  minutes,
  onClose,
  onPick,
}: {
  day: string;
  slots: readonly Slot[];
  current: number | undefined;
  quote: boolean;
  minutes: number;
  onClose: () => void;
  onPick: (hour: number) => void;
}) {
  const { t, lang, duration } = useT();
  const [pick, setPick] = useState(current);
  const open = slots.filter((slot) => slot.available).map((slot) => slot.start_hour);
  const visit = (h: number) => t(h < 12 ? 'dfAmVisit' : 'dfPmVisit');
  const chips = (hours: number[]) => (
    <FilterChips
      options={hours.map((h) => ({
        key: String(h),
        // English reads "9 AM" as everywhere else, not "9:00".
        label: quote ? visit(h) : lang === 'ko' ? t('wishHourChip', { h: h % 12 || 12 }) : hourLabel(h, lang),
      }))}
      value={pick === undefined ? '' : String(pick)}
      onChange={(k) => setPick(Number(k))}
      inset={0}
      wrap
    />
  );
  const group = (label: string, hours: number[]) =>
    hours.length ? (
      <View style={s.group}>
        <Txt variant="small" color={light.inkMuted}>
          {label}
        </Txt>
        {chips(hours)}
      </View>
    ) : null;
  const last = open.at(-1);
  return (
    <BottomSheet
      visible
      title={t('wishHourTitle', { day: dateLabel(day, lang) })}
      onClose={onClose}
      closeLabel={t('close')}
    >
      <View style={s.body}>
        {quote ? (
          chips(open)
        ) : (
          <>
            {group(
              t('wishAm'),
              open.filter((h) => h < 12),
            )}
            {group(
              t('wishPm'),
              open.filter((h) => h >= 12),
            )}
          </>
        )}
        {!quote && minutes > 0 && last !== undefined ? (
          <Txt variant="small" color={light.inkMuted}>
            {t('wishHourNote', { duration: duration(minutes), hour: hourLabel(last, lang) })}
          </Txt>
        ) : null}
        <PrimaryButton
          label={
            pick === undefined
              ? t('wishPickNone')
              : t('wishPick', { value: quote ? visit(pick) : hourLabel(pick, lang) })
          }
          disabled={pick === undefined}
          onPress={() => pick !== undefined && onPick(pick)}
        />
      </View>
    </BottomSheet>
  );
}

const s = StyleSheet.create({
  body: { gap: space.md, paddingBottom: space.xxl },
  group: { gap: space.xs },
});

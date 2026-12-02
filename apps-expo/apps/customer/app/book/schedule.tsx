import { useQuery } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { getSlots, useApi } from '@uzipsa/api';
import { hourLabel, seoulDate, shiftMonth } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { MIN_TOUCH, MonthCalendar, PrimaryButton, Txt, light, radii, space } from '@uzipsa/ui';

import { ConsultButton } from '../../src/consult';
import { updateDraft, useDraft } from '../../src/draft';
import { firstWishDay, lastWishDay } from '../../src/flow';
import { useConsultFirst } from '../../src/gates';
import { Loading, Screen, Section } from '../../src/screen';

/**
 * 희망 날짜/시간 (c09). The day is a wish: staff set the real visit in the payment request. Hours come from the
 * server's slots; a full one shows 마감.
 */
export default function Schedule() {
  const { t, lang, monthTitle } = useT();
  const api = useApi();
  const router = useRouter();
  const draft = useDraft();
  const consult = useConsultFirst();
  const first = firstWishDay();
  const last = lastWishDay();
  const day = draft?.visitDate ?? first;
  const [month, setMonth] = useState(() => ({ year: Number(day.slice(0, 4)), month: Number(day.slice(5, 7)) }));
  const quote = draft?.quote ?? false;
  const slots = useQuery({ queryKey: ['slots', day, quote], queryFn: () => getSlots(api, day, quote) });

  const pickDay = (d: string) => updateDraft({ visitDate: d, startHour: undefined });
  const hourName = (h: number) => (quote ? t(h < 12 ? 'dfAmVisit' : 'dfPmVisit') : hourLabel(h, lang));

  return (
    <Screen
      title={t('dfDateTitle')}
      footer={
        draft?.needsPrep ? (
          <PrimaryButton
            label={t('next')}
            disabled={draft.startHour === undefined}
            onPress={() => router.push('/book/prep')}
          />
        ) : (
          <ConsultButton />
        )
      }
    >
      {consult ? (
        <Txt variant="small" color={light.inkMuted}>
          {t('dfWishNote')}
        </Txt>
      ) : null}
      <MonthCalendar
        year={month.year}
        month={month.month}
        today={seoulDate()}
        selected={day}
        lang={lang}
        labels={{
          title: monthTitle(month.year, month.month),
          prev: t('calPrevMonth'),
          next: t('calNextMonth'),
          count: (date) => date,
        }}
        isDisabled={(d) => d < first || d > last}
        onSelect={pickDay}
        onMonth={(by) => setMonth((m) => shiftMonth(m.year, m.month, by))}
      />
      <Section title={t('dfVisitTime')}>
        {slots.data === undefined ? (
          <Loading error={slots.error} onRetry={() => void slots.refetch()} />
        ) : (
          <View style={s.slots}>
            {slots.data.map((slot) => {
              const on = draft?.startHour === slot.start_hour && draft.visitDate === day;
              const note = !slot.available
                ? t('dfSlotClosed')
                : slot.seats_left
                  ? t('seatsLeft', { count: slot.seats_left })
                  : null;
              return (
                <Pressable
                  key={slot.start_hour}
                  accessibilityRole="button"
                  accessibilityState={{ selected: on, disabled: !slot.available }}
                  disabled={!slot.available}
                  onPress={() => updateDraft({ visitDate: day, startHour: slot.start_hour })}
                  style={[s.slot, on ? s.slotOn : null, !slot.available ? s.slotOff : null]}
                >
                  <Txt weight="700" color={slot.available ? light.ink : light.inkMuted}>
                    {hourName(slot.start_hour)}
                  </Txt>
                  {note ? (
                    <Txt variant="small" color={light.inkMuted}>
                      {note}
                    </Txt>
                  ) : null}
                </Pressable>
              );
            })}
          </View>
        )}
      </Section>
      <Txt variant="small" color={light.inkMuted}>
        {t('dfDateNote')}
      </Txt>
    </Screen>
  );
}

const s = StyleSheet.create({
  slots: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  slot: {
    minWidth: 96,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.md,
    paddingVertical: space.sm,
    borderRadius: radii.chip,
    borderWidth: 1,
    borderColor: light.line,
    alignItems: 'center',
    justifyContent: 'center',
  },
  slotOn: { borderColor: light.brand, borderWidth: 1.5, backgroundColor: light.primaryTint },
  slotOff: { backgroundColor: light.surfaceHigh },
});

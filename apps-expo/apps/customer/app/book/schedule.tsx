import { useQuery } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { getSlots, useApi } from '@uzipsa/api';
import { dateLabel, listMinutes } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Icon, PrimaryButton, SecondaryButton, Txt, light, space } from '@uzipsa/ui';

import { useServices } from '../../src/api';
import { ConsultButton } from '../../src/consult';
import { updateDraft, useDraft } from '../../src/draft';
import { firstWishDay, hourWindow } from '../../src/flow';
import { useConsultFirst } from '../../src/gates';
import { Loading, Screen } from '../../src/screen';
import { DaySheet, HourSheet } from '../../src/wish';

/**
 * 희망 날짜·시간 (c09). The day is a wish: staff set the real visit in the payment request. 변경 opens the day sheet
 * (c09a) or the hour sheet (c09b, the server's open slots). 다음 → 준비물 안내 (c10), or the consultation ask (c11).
 */
export default function Schedule() {
  const { t, lang, duration } = useT();
  const api = useApi();
  const router = useRouter();
  const draft = useDraft();
  const consult = useConsultFirst();
  const sv = useServices().data?.find((x) => x.code === draft?.service);
  const minutes = sv ? listMinutes(sv, { unit: draft?.unitIndex ?? undefined, counts: draft?.counts }) : 0;
  const day = draft?.visitDate ?? firstWishDay();
  const quote = draft?.quote ?? false;
  const slots = useQuery({ queryKey: ['slots', day, quote], queryFn: () => getSlots(api, day, quote) });
  const [sheet, setSheet] = useState<'day' | 'hour' | null>(null);
  const hour = draft?.startHour;
  const hourName = (h: number) => (quote ? t(h < 12 ? 'dfAmVisit' : 'dfPmVisit') : hourWindow(h, lang));

  return (
    <Screen
      footer={
        draft?.needsPrep ? (
          <PrimaryButton label={t('next')} disabled={hour === undefined} onPress={() => router.push('/book/prep')} />
        ) : (
          <ConsultButton />
        )
      }
    >
      <View style={s.head}>
        <View style={s.headText}>
          <Txt variant="headline">{t('dfDateTitle')}</Txt>
          {consult ? (
            <Txt variant="small" color={light.inkSoft}>
              {t('dfWishNote')}
            </Txt>
          ) : null}
        </View>
        <Icon id="manager_avatar" size={60} />
      </View>
      <View style={s.rows}>
        {minutes > 0 ? <Fact label={t('dfServiceTime')} value={t('about', { value: duration(minutes) })} /> : null}
        <Fact label={t('wishDay')} value={dateLabel(day, lang)} onChange={() => setSheet('day')} />
        <Fact
          label={t('wishHour')}
          value={hour === undefined ? t('wishHourNone') : hourName(hour)}
          placeholder={hour === undefined}
          onChange={() => setSheet('hour')}
        />
      </View>
      {sheet === 'day' ? (
        <DaySheet
          day={day}
          onClose={() => setSheet(null)}
          onPick={(d) => {
            // Another day has other open hours: the hour is picked again.
            if (d !== day) updateDraft({ visitDate: d, startHour: undefined });
            setSheet(null);
          }}
        />
      ) : null}
      {sheet === 'hour' && slots.data === undefined ? (
        <Loading error={slots.error} onRetry={() => void slots.refetch()} />
      ) : null}
      {sheet === 'hour' && slots.data !== undefined ? (
        <HourSheet
          day={day}
          slots={slots.data}
          current={hour}
          quote={quote}
          minutes={minutes}
          onClose={() => setSheet(null)}
          onPick={(h) => {
            updateDraft({ visitDate: day, startHour: h });
            setSheet(null);
          }}
        />
      ) : null}
    </Screen>
  );
}

/** One line between hairlines: grey label over the bold value, and 변경 when it can be changed. */
function Fact({
  label,
  value,
  placeholder = false,
  onChange,
}: {
  label: string;
  value: string;
  placeholder?: boolean;
  onChange?: () => void;
}) {
  const { t } = useT();
  return (
    <View style={s.fact}>
      <View style={s.factText}>
        <Txt variant="small" color={light.inkMuted}>
          {label}
        </Txt>
        <Txt variant="titleSmall" weight="700" color={placeholder ? light.inkMuted : light.ink}>
          {value}
        </Txt>
      </View>
      {onChange ? <SecondaryButton label={t('change')} onPress={onChange} /> : null}
    </View>
  );
}

const s = StyleSheet.create({
  head: { flexDirection: 'row', alignItems: 'flex-start', gap: space.md },
  headText: { flex: 1, gap: 6 },
  rows: { marginTop: space.xs, borderTopWidth: 1, borderTopColor: light.line },
  fact: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingVertical: space.lg,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  factText: { flex: 1, gap: space.xs },
});

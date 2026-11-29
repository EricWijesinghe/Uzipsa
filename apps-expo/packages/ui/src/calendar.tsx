import { Pressable, StyleSheet, View } from 'react-native';

import { monthGrid } from '@uzipsa/domain';

import { TextButton } from './controls';
import { Txt } from './text';
import { light, MIN_TOUCH, radii, space } from './tokens';

const SUNDAY = Date.UTC(2026, 10, 1); // 1 Nov 2026 was a Sunday

/** Narrow weekday names, Sunday first: 일 월 화 … / S M T …. */
export const weekdayNames = (lang: 'ko' | 'en') =>
  Array.from({ length: 7 }, (_, i) =>
    new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', { weekday: 'narrow', timeZone: 'UTC' }).format(
      SUNDAY + i * 86_400_000,
    ),
  );

/**
 * Month grid, Sunday first, a count under each day that has bookings, today bold, the picked day outlined
 * (console 예약 일정 k05/k06, customer 내 예약).
 */
export function MonthCalendar({
  year,
  month,
  today,
  selected,
  counts = {},
  lang,
  labels,
  onSelect,
  onMonth,
  isDisabled,
  tiles = false,
}: {
  year: number;
  month: number;
  today: string;
  selected?: string | null;
  counts?: Readonly<Record<string, number>>;
  lang: 'ko' | 'en';
  labels: { title: string; prev: string; next: string; count: (date: string, n: number) => string };
  onSelect: (date: string) => void;
  onMonth: (by: -1 | 1) => void;
  /** Days that cannot be picked (outside a booking window): greyed and not pressable. */
  isDisabled?: (date: string) => boolean;
  /** Console: days with bookings on a tinted tile, the count bold under the day, chevron month buttons. */
  tiles?: boolean;
}) {
  const names = weekdayNames(lang);
  return (
    <View style={s.root}>
      <View style={s.head}>
        {tiles ? (
          <Chevron glyph="‹" label={labels.prev} onPress={() => onMonth(-1)} />
        ) : (
          <TextButton label={`‹ ${labels.prev}`} onPress={() => onMonth(-1)} />
        )}
        <Txt variant="titleSmall" accessibilityRole="header">
          {labels.title}
        </Txt>
        {tiles ? (
          <Chevron glyph="›" label={labels.next} onPress={() => onMonth(1)} />
        ) : (
          <TextButton label={`${labels.next} ›`} onPress={() => onMonth(1)} />
        )}
      </View>
      <View style={s.week}>
        {names.map((n, i) => (
          <Txt
            key={i}
            variant="small"
            color={i === 0 ? light.sunday : i === 6 ? light.saturday : light.inkMuted}
            style={s.weekday}
          >
            {n}
          </Txt>
        ))}
      </View>
      {monthGrid(year, month).map((week, w) => (
        <View key={w} style={s.week}>
          {week.map((day, i) => {
            if (!day) return <View key={i} style={[s.cell, tiles ? s.tile : null]} />;
            const n = counts[day] ?? 0;
            const isToday = day === today;
            const isSelected = day === selected;
            const off = isDisabled?.(day) ?? false;
            return (
              <Pressable
                key={day}
                accessibilityRole="button"
                accessibilityState={{ selected: isSelected, disabled: off }}
                accessibilityLabel={labels.count(day, n)}
                disabled={off}
                onPress={() => onSelect(day)}
                style={[
                  s.cell,
                  tiles ? s.tile : null,
                  tiles && n > 0 ? s.tileOn : null,
                  isSelected ? s.selected : null,
                ]}
              >
                <Txt
                  variant="body"
                  weight={isToday ? '800' : undefined}
                  color={off ? light.line : i === 0 ? light.sunday : i === 6 ? light.saturday : light.ink}
                  style={s.cellText}
                >
                  {String(Number(day.slice(8)))}
                </Txt>
                {n > 0 ? (
                  <Txt variant="small" weight={tiles ? '700' : undefined} color={light.brand} style={s.cellText}>
                    {String(n)}
                  </Txt>
                ) : null}
              </Pressable>
            );
          })}
        </View>
      ))}
    </View>
  );
}

function Chevron({ glyph, label, onPress }: { glyph: string; label: string; onPress: () => void }) {
  return (
    <Pressable accessibilityRole="button" accessibilityLabel={label} onPress={onPress} hitSlop={4} style={s.chevron}>
      <Txt variant="headline" color={light.inkSoft} accessible={false}>
        {glyph}
      </Txt>
    </Pressable>
  );
}

const s = StyleSheet.create({
  root: { gap: space.xs },
  head: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  week: { flexDirection: 'row' },
  cell: { flex: 1, minHeight: MIN_TOUCH + 8, alignItems: 'center', justifyContent: 'center', borderRadius: radii.chip },
  cellText: { textAlign: 'center' },
  // Each name takes its column's width, so 일 … 토 sit over their days (without flex they bunched up on the left).
  weekday: { flex: 1, textAlign: 'center' },
  selected: { borderWidth: 1.5, borderColor: light.brand },
  // Flutter console grid: 52 px tiles 2 px apart, tinted when the day has paid visits.
  tile: { minHeight: 52, margin: 2, borderRadius: 8 },
  tileOn: { backgroundColor: light.primaryTint },
  chevron: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
});

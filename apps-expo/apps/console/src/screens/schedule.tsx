// 예약 일정 (k05, k06): bookings from today under day headers, filters, and the calendar of paid bookings.
// Picking a calendar day lists only that day's paid bookings. A row opens the detail (k07) in place of the calendar.

import { useLocalSearchParams } from 'expo-router';
import { useState, type ReactNode } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';

import { adminBookings, adminServices, type AdminBookingQuery, type Api, type Booking } from '@uzipsa/api';
import { dateLabel, hourLabel, seoulDate, shiftMonth, v1Stage, STAGE_KEYS, STAGES, type Stage } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import {
  EmptyState,
  Field,
  FilterChips,
  MonthCalendar,
  SecondaryButton,
  StatusPill,
  TextButton,
  Txt,
  light,
  space,
  MIN_TOUCH,
} from '@uzipsa/ui';

import { Loaded, MoreButton, str, ToggleRow, useAdmin, useAdminPages, useDetailOpen, useWide } from '../kit';
import { BookingDetail } from './booking-detail';

export type StageFilter = 'all' | Stage;

export interface ScheduleFilters {
  q: string;
  service: string | null;
  past: boolean;
  stage: StageFilter;
  /** A calendar day: that day's paid bookings only. */
  day: string | null;
}

export const NO_FILTERS: ScheduleFilters = { q: '', service: null, past: false, stage: 'all', day: null };

/**
 * Server query for the filters. From today unless past bookings are included, a search is typed (searches every
 * date) or a day is picked. Consultation and payment request are both status 0: the list splits them afterwards.
 */
export function scheduleQuery(f: ScheduleFilters, today: string): AdminBookingQuery {
  const status =
    f.stage === 'consult' || f.stage === 'requested' ? 0 : f.stage === 'done' ? 3 : f.stage === 'cancelled' ? -1 : null;
  const q = f.q.trim();
  return {
    status,
    service: f.service,
    from: f.day ?? (f.past || q ? null : today),
    to: f.day,
    q: q || null,
  };
}

export const matchesStage = (stage: StageFilter, b: Booking) => stage === 'all' || v1Stage(b) === stage;

/** Rows grouped under their visit day, in the server's order, each day by start hour. */
export function byDay(rows: readonly Booking[]): { date: string; rows: Booking[] }[] {
  const days = new Map<string, Booking[]>();
  for (const b of rows) days.set(b.visit_date, [...(days.get(b.visit_date) ?? []), b]);
  return [...days].map(([date, list]) => ({ date, rows: [...list].sort((a, c) => a.start_hour - c.start_hour) }));
}

/** Paid visits per day: paid and assigned (status 1, 2) and done (3), as the Flutter console counted them. */
export function paidCounts(rows: readonly Booking[]): Record<string, number> {
  const counts: Record<string, number> = {};
  for (const b of rows) {
    const stage = v1Stage(b);
    if (stage === 'paid' || stage === 'done') counts[b.visit_date] = (counts[b.visit_date] ?? 0) + 1;
  }
  return counts;
}

/** Most pages the calendar follows for one month (100 rows each), as the Flutter console did. */
export const CALENDAR_PAGES = 21;

export async function paidMonth(api: Api, year: number, month: number) {
  const mm = String(month).padStart(2, '0');
  const from = `${year}-${mm}-01`;
  const to = new Date(Date.UTC(year, month, 0)).toISOString().slice(0, 10);
  const rows: Booking[] = [];
  let cursor: string | null = null;
  for (let i = 0; i < CALENDAR_PAGES; i += 1) {
    // The whole month whatever the list's filters say (지난 예약 포함 off still counts earlier days).
    const p = await adminBookings(api, { from, to, stage: 'visits', limit: 100, cursor });
    rows.push(...p.items);
    cursor = p.next;
    if (!cursor) break;
  }
  return paidCounts(rows);
}

/** "오늘 · 11월 24일 (화)" for today, else the day alone. */
export const dayHeader = (t: T, date: string, today: string, lang: 'ko' | 'en') =>
  date === today ? `${t('cToday')} · ${dateLabel(date, lang)}` : dateLabel(date, lang);

/** First two words of the road address: the area a row shows. */
export const areaOf = (b: Booking) =>
  str((b.address as Record<string, unknown> | undefined)?.road_address)
    .split(' ')
    .slice(0, 2)
    .join(' ');

export default function ScheduleScreen() {
  const wide = useWide();
  const { t } = useT();
  const { booking: linked } = useLocalSearchParams<{ booking?: string }>();
  const [filters, setFilters] = useState<ScheduleFilters>(NO_FILTERS);
  const [selected, setSelected] = useState<string | null>(linked ?? null);
  const today = seoulDate();
  const set = (patch: Partial<ScheduleFilters>) => setFilters({ ...filters, ...patch });
  const pickDay = (day: string) => setFilters({ ...filters, day, stage: 'paid' });

  useDetailOpen(!wide && selected !== null);
  const list = <BookingList filters={filters} set={set} today={today} selected={selected} onSelect={setSelected} />;
  const calendar = <PaidCalendar today={today} picked={filters.day} onPick={pickDay} />;
  if (!wide) {
    if (selected) return <BookingDetail id={selected} onBack={() => setSelected(null)} />;
    return (
      <View style={s.grow}>
        <Collapsible title={t('cCalTitle')}>{calendar}</Collapsible>
        {list}
      </View>
    );
  }
  return (
    <View style={s.split}>
      <View style={s.grow}>{list}</View>
      <View style={s.side}>
        {selected ? (
          <BookingDetail id={selected} onBack={() => setSelected(null)} key={selected} />
        ) : (
          <ScrollView contentContainerStyle={s.pad}>
            <Txt variant="titleSmall" weight="700" accessibilityRole="header">
              {t('cCalTitle')}
            </Txt>
            {calendar}
          </ScrollView>
        )}
      </View>
    </View>
  );
}

function Collapsible({ title, children }: { title: string; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  return (
    <View style={s.collapse}>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={title}
        accessibilityState={{ expanded: open }}
        onPress={() => setOpen(!open)}
        style={s.collapseHead}
      >
        <Txt weight="700">{title}</Txt>
        <Txt color={light.inkMuted}>{open ? '▴' : '▾'}</Txt>
      </Pressable>
      {open ? children : null}
    </View>
  );
}

function Filters({ filters, set }: { filters: ScheduleFilters; set: (p: Partial<ScheduleFilters>) => void }) {
  const { t, service, lang } = useT();
  const wide = useWide();
  const [q, setQ] = useState(filters.q);
  const services = useAdmin(['services'], adminServices);
  const codes = (services.data ?? []).map((sv) => sv.code);
  return (
    <View style={s.filters}>
      <Field
        value={q}
        onChangeText={setQ}
        placeholder={t('cSearch')}
        accessibilityLabel={t('cSearch')}
        returnKeyType="search"
        onSubmitEditing={() => set({ q, day: null })}
      />
      <FilterChips
        inset={0}
        wrap={wide}
        options={[{ key: '', label: t('cAllServices') }, ...codes.map((c) => ({ key: c, label: service(c) }))]}
        value={filters.service ?? ''}
        onChange={(c) => set({ service: c || null })}
      />
      <ToggleRow label={t('cSchedPast')} value={filters.past} onChange={(past) => set({ past })} />
      <FilterChips
        inset={0}
        options={[
          { key: 'all' as StageFilter, label: t('cAllStatus') },
          ...STAGES.map((st) => ({ key: st as StageFilter, label: t(STAGE_KEYS[st]) })),
        ]}
        value={filters.stage}
        onChange={(stage) => set({ stage, day: stage === 'paid' ? filters.day : null })}
      />
      {filters.day ? (
        <View style={s.dayChip}>
          <SecondaryButton
            label={`${dateLabel(filters.day, lang)} ✕`}
            onPress={() => set({ day: null, stage: 'all' })}
          />
        </View>
      ) : null}
    </View>
  );
}

function BookingList({
  filters,
  set,
  today,
  selected,
  onSelect,
}: {
  filters: ScheduleFilters;
  set: (p: Partial<ScheduleFilters>) => void;
  today: string;
  selected: string | null;
  onSelect: (id: string) => void;
}) {
  const { t, lang } = useT();
  const query = scheduleQuery(filters, today);
  const pages = useAdminPages(['bookings', query], (api, cursor) => adminBookings(api, { ...query, cursor }));
  // A page with no matching rows still lets the next page load: the split by stage happens after fetching.
  const rows = pages.rows.filter((b) => matchesStage(filters.stage, b));
  return (
    <ScrollView contentContainerStyle={s.listBody}>
      <Filters filters={filters} set={set} />
      <Loaded query={pages}>
        {() => (
          <>
            {rows.length === 0 ? <EmptyState message={t('cNoResults')} /> : null}
            {byDay(rows).map((day) => (
              <View key={day.date}>
                <Txt variant="label" color={light.inkSoft} style={s.dayHead} accessibilityRole="header">
                  {dayHeader(t, day.date, today, lang)}
                </Txt>
                {day.rows.map((b) => (
                  <BookingRow key={b.id} b={b} selected={b.id === selected} onPress={() => onSelect(b.id)} />
                ))}
              </View>
            ))}
            <MoreButton pages={pages} />
          </>
        )}
      </Loaded>
    </ScrollView>
  );
}

export function BookingRow({ b, selected, onPress }: { b: Booking; selected: boolean; onPress: () => void }) {
  const { t, service, won, lang } = useT();
  const stage = v1Stage(b);
  const amount = b.final_price ?? b.estimate;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ selected }}
      onPress={onPress}
      style={({ hovered }) => [s.row, selected ? s.on : hovered ? s.hover : null]}
    >
      <View style={s.rowTop}>
        <Txt weight="700" style={s.grow}>{`${hourLabel(b.start_hour, lang)} · ${service(b.service_code)}`}</Txt>
        <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
      </View>
      <Txt variant="small" color={light.inkMuted}>
        {[b.number, areaOf(b), amount == null ? '' : won(amount)].filter(Boolean).join(' · ')}
      </Txt>
    </Pressable>
  );
}

function PaidCalendar({
  today,
  picked,
  onPick,
}: {
  today: string;
  picked: string | null;
  onPick: (day: string) => void;
}) {
  const { t, lang, monthTitle } = useT();
  const [month, setMonth] = useState({ year: Number(today.slice(0, 4)), month: Number(today.slice(5, 7)) });
  const counts = useAdmin(['paid-calendar', month.year, month.month], (api) => paidMonth(api, month.year, month.month));
  return (
    <View style={s.calendar}>
      <MonthCalendar
        tiles
        year={month.year}
        month={month.month}
        today={today}
        selected={picked}
        counts={counts.data ?? {}}
        lang={lang}
        labels={{
          title: monthTitle(month.year, month.month),
          prev: t('calPrevMonth'),
          next: t('calNextMonth'),
          count: (date, n) => t('calCount', { date: dateLabel(date, lang), count: n }),
        }}
        onSelect={onPick}
        onMonth={(by) => setMonth(shiftMonth(month.year, month.month, by))}
      />
      {counts.isError ? <TextButton label={t('retry')} onPress={() => void counts.refetch()} /> : null}
    </View>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1 },
  split: { flex: 1, flexDirection: 'row' },
  side: { width: 420, borderLeftWidth: 1, borderLeftColor: light.line, backgroundColor: light.surface },
  pad: { padding: space.lg, gap: space.md },
  listBody: { padding: space.lg, gap: space.sm },
  filters: { gap: space.sm },
  dayChip: { alignSelf: 'flex-start' },
  dayHead: { paddingTop: space.md, paddingBottom: space.xs },
  row: {
    gap: space.xs,
    padding: space.md,
    minHeight: MIN_TOUCH,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
    backgroundColor: light.surface,
  },
  rowTop: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  on: { backgroundColor: light.primaryTint },
  hover: { backgroundColor: light.surfaceHigh },
  calendar: { gap: space.sm },
  collapse: {
    backgroundColor: light.surface,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
    paddingHorizontal: space.lg,
  },
  collapseHead: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', minHeight: MIN_TOUCH },
});

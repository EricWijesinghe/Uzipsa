// 예약 일정 (k05, k05a, k06): bookings from today under day headers, filters, and the calendar of paid bookings.
// 전체 서비스 opens the service list under its button (k05a); a picked service shows as a chip with ✕. 모든 지역 (shown
// once 서비스 지역 has an area switched on) filters by service area the same way.
// Picking a calendar day lists only that day's paid bookings. A row opens the detail (k07) in place of the calendar.

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useLocalSearchParams } from 'expo-router';
import { useRef, useState, type ComponentRef, type ReactNode } from 'react';
import { Pressable, ScrollView, StyleSheet, TextInput, View } from 'react-native';

import {
  adminBookings,
  adminServices,
  serviceAreas,
  type AdminBookingQuery,
  type Api,
  type Booking,
} from '@uzipsa/api';
import { dateLabel, hourLabel, seoulDate, shiftMonth, v1Stage, STAGE_KEYS, STAGES, type Stage } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import {
  EmptyState,
  Icon,
  MonthCalendar,
  StatusPill,
  TextButton,
  Txt,
  light,
  radii,
  space,
  textFont,
  MIN_TOUCH,
} from '@uzipsa/ui';

import { Loaded, MoreButton, str, useAdmin, useAdminPages, useDetailOpen, useDetailParam, useWide } from '../kit';
import { BookingDetail } from './booking-detail';
import { DropMenu } from './drop-menu';

export type StageFilter = 'all' | Stage;

export interface ScheduleFilters {
  q: string;
  service: string | null;
  /** A service area's code (서비스 지역). */
  area?: string | null;
  past: boolean;
  stage: StageFilter;
  /** A calendar day: that day's paid bookings only. */
  day: string | null;
}

export const NO_FILTERS: ScheduleFilters = { q: '', service: null, past: false, stage: 'all', day: null };

/** Filters a link opens the list with (the home screen's cards): `stage` one of the stages, `day` a YYYY-MM-DD paid day. */
export function linkedFilters(stage?: string, day?: string): ScheduleFilters {
  if (day && /^\d{4}-\d{2}-\d{2}$/.test(day)) return { ...NO_FILTERS, day, stage: 'paid' };
  return (STAGES as readonly string[]).includes(stage ?? '') ? { ...NO_FILTERS, stage: stage as Stage } : NO_FILTERS;
}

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
    ...(f.area ? { area: f.area } : {}),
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

/** A row's short service name: "에어컨 청소" reads "에어컨" (design v1.9 k05). */
export const shortService = (name: string) => name.replace(/ (청소|cleaning)$/i, '');

/** "오전 9시 · 에어컨", "희망 오전 8시 · 입주" before a payment request sets the visit. */
export function rowTitle(l: { t: T; service: (code: string) => string; lang: 'ko' | 'en' }, b: Booking) {
  const hour = hourLabel(b.start_hour, l.lang);
  return `${b.final_price == null ? l.t('cHopeTime', { time: hour }) : hour} · ${shortService(l.service(b.service_code))}`;
}

/** "BK2611-00151 · 용산구 · 119,000원", the estimate as "예상 484,000원" before a payment request. */
export function rowFacts(l: { t: T; won: (n: number) => string }, b: Booking) {
  const amount =
    b.final_price != null
      ? l.won(b.final_price)
      : b.estimate != null
        ? l.t('cEstimateAmount', { amount: l.won(b.estimate) })
        : '';
  return [b.number, areaOf(b), amount].filter(Boolean).join(' · ');
}

/** The district of the road address ("용산구", design v1.9 k05): its 구 or 군, else the second word. */
export function areaOf(b: Booking) {
  const words = str((b.address as Record<string, unknown> | undefined)?.road_address)
    .split(' ')
    .filter(Boolean);
  return words.find((w) => /[구군]$/.test(w)) ?? words[1] ?? words[0] ?? '';
}

export default function ScheduleScreen() {
  const wide = useWide();
  const { t } = useT();
  const { stage, day } = useLocalSearchParams<{ stage?: string; day?: string }>();
  const [filters, setFilters] = useState<ScheduleFilters>(() => linkedFilters(stage, day));
  const [booking, open, close] = useDetailParam('booking', '/schedule', wide);
  const selected = booking ?? null;
  const today = seoulDate();
  const set = (patch: Partial<ScheduleFilters>) => setFilters({ ...filters, ...patch });
  const pickDay = (day: string) => setFilters({ ...filters, day, stage: 'paid' });

  useDetailOpen(!wide && selected !== null);
  const list = <BookingList filters={filters} set={set} today={today} selected={selected} onSelect={open} />;
  const calendar = <PaidCalendar today={today} picked={filters.day} onPick={pickDay} />;
  if (!wide) {
    if (selected) return <BookingDetail id={selected} onBack={close} />;
    return (
      <View style={s.grow}>
        <Collapsible title={t('cCalTitle')}>{calendar}</Collapsible>
        {list}
      </View>
    );
  }
  return (
    <View style={s.split}>
      <View style={s.listPane}>{list}</View>
      <View style={s.grow}>
        {selected ? (
          <BookingDetail id={selected} onBack={close} key={selected} />
        ) : (
          <ScrollView contentContainerStyle={s.pad}>
            <Txt variant="titleSmall" weight="700" accessibilityRole="header">
              {t('cCalTitle')}
            </Txt>
            {calendar}
            <Txt variant="small" color={light.inkMuted}>
              {t('cCalNote')}
            </Txt>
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
  const [q, setQ] = useState(filters.q);
  const [menu, setMenu] = useState(false);
  const button = useRef<ComponentRef<typeof Pressable>>(null);
  const services = useAdmin(['services'], adminServices);
  const codes = (services.data ?? []).map((sv) => sv.code);
  const serviceName = filters.service ? service(filters.service) : null;
  return (
    <View style={s.filters}>
      <View style={s.searchRow}>
        <View style={s.search}>
          <MaterialIcons name="search" size={20} color={light.inkMuted} />
          <TextInput
            value={q}
            onChangeText={setQ}
            placeholder={t('cSchedSearch')}
            placeholderTextColor={light.inkMuted}
            accessibilityLabel={t('cSearch')}
            returnKeyType="search"
            onSubmitEditing={() => set({ q, day: null })}
            style={[s.searchInput, textFont()]}
          />
        </View>
        <Pressable
          ref={button}
          accessibilityRole="button"
          accessibilityLabel={serviceName ?? t('cAllServices')}
          accessibilityState={{ expanded: menu }}
          onPress={() => setMenu(!menu)}
          style={[s.outlined, menu ? s.outlinedOn : null]}
        >
          <MaterialIcons name="tune" size={18} color={light.ink} />
          <Txt variant="label">{serviceName ?? t('cAllServices')}</Txt>
        </Pressable>
        <AreaFilter value={filters.area ?? null} onPick={(area) => set({ area })} />
      </View>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} style={s.chipRow} contentContainerStyle={s.chips}>
        {serviceName ? <Chip label={serviceName} on onClear={() => set({ service: null })} /> : null}
        {filters.day ? (
          <Chip label={dateLabel(filters.day, lang)} on onClear={() => set({ day: null, stage: 'all' })} />
        ) : null}
        <Chip label={t('cSchedPast')} on={filters.past} onPress={() => set({ past: !filters.past })} />
        {(['all', ...STAGES] as StageFilter[]).map((st) => (
          <Chip
            key={st}
            label={st === 'all' ? t('cAllStatus') : t(STAGE_KEYS[st])}
            on={filters.stage === st}
            onPress={() => set({ stage: st, day: st === 'paid' ? filters.day : null })}
          />
        ))}
      </ScrollView>
      <DropMenu
        visible={menu}
        anchor={button}
        width={220}
        align="right"
        options={[{ key: '', label: t('cAllServices') }, ...codes.map((c) => ({ key: c, label: service(c) }))]}
        value={filters.service ?? ''}
        onPick={(c) => {
          setMenu(false);
          set({ service: c || null });
        }}
        onClose={() => setMenu(false)}
        closeLabel={t('close')}
      />
    </View>
  );
}

/** 모든 지역: the switched-on service areas under a button like 전체 서비스; nothing until one is switched on. */
function AreaFilter({ value, onPick }: { value: string | null; onPick: (area: string | null) => void }) {
  const { t, lang } = useT();
  const [menu, setMenu] = useState(false);
  const button = useRef<ComponentRef<typeof Pressable>>(null);
  const areas = (useAdmin(['service-areas'], serviceAreas).data?.items ?? []).filter((a) => a.active);
  if (areas.length === 0) return null;
  const nameOf = (a: (typeof areas)[number]) => (lang === 'en' && a.name_en ? a.name_en : a.name);
  const picked = areas.find((a) => a.code === value);
  const label = picked ? nameOf(picked) : t('saAllAreas');
  return (
    <>
      <Pressable
        ref={button}
        accessibilityRole="button"
        accessibilityLabel={label}
        accessibilityState={{ expanded: menu }}
        onPress={() => setMenu(!menu)}
        style={[s.outlined, menu || picked ? s.outlinedOn : null]}
      >
        <MaterialIcons name="place" size={18} color={light.ink} />
        <Txt variant="label">{label}</Txt>
      </Pressable>
      <DropMenu
        visible={menu}
        anchor={button}
        width={220}
        align="right"
        options={[{ key: '', label: t('saAllAreas') }, ...areas.map((a) => ({ key: a.code, label: nameOf(a) }))]}
        value={value ?? ''}
        onPick={(c) => {
          setMenu(false);
          onPick(c || null);
        }}
        onClose={() => setMenu(false)}
        closeLabel={t('close')}
      />
    </>
  );
}

const CHIP = 36;
const CHIP_SLOP = { top: (MIN_TOUCH - CHIP) / 2, bottom: (MIN_TOUCH - CHIP) / 2 };

/** A filter chip: a toggle, or (with `onClear`) a picked filter whose ✕ lifts it. */
function Chip({
  label,
  on,
  onPress,
  onClear,
}: {
  label: string;
  on: boolean;
  onPress?: () => void;
  onClear?: () => void;
}) {
  const { t } = useT();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={onClear ? t('cClearFilter', { name: label }) : label}
      accessibilityState={onClear ? undefined : { selected: on }}
      onPress={onClear ?? onPress}
      hitSlop={CHIP_SLOP}
      style={[s.chip, on ? s.chipOn : null]}
    >
      <Txt variant="label" color={on ? light.brand : light.inkSoft}>
        {label}
      </Txt>
      {onClear ? <MaterialIcons name="close" size={16} color={light.brand} /> : null}
    </Pressable>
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
    <View style={s.grow}>
      <Filters filters={filters} set={set} />
      <ScrollView>
        <Loaded query={pages}>
          {() => (
            <>
              {rows.length === 0 ? (
                <EmptyState message={t(filters.service && !filters.q.trim() ? 'cNoServiceBookings' : 'cNoResults')} />
              ) : null}
              {byDay(rows).map((day) => (
                <View key={day.date}>
                  <Txt
                    variant="label"
                    weight="700"
                    color={day.date === today ? light.brand : light.ink}
                    style={s.dayHead}
                    accessibilityRole="header"
                  >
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
    </View>
  );
}

export function BookingRow({ b, selected, onPress }: { b: Booking; selected: boolean; onPress: () => void }) {
  const labels = useT();
  const { t } = labels;
  const stage = v1Stage(b);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ selected }}
      onPress={onPress}
      style={({ hovered }) => [s.row, selected ? s.on : hovered ? s.hover : null]}
    >
      <Icon id={`svc_${b.service_code}`} size={36} />
      <View style={s.grow}>
        <Txt weight="700" numberOfLines={1}>
          {rowTitle(labels, b)}
        </Txt>
        <Txt variant="small" color={light.inkMuted} numberOfLines={1} style={s.facts}>
          {rowFacts(labels, b)}
        </Txt>
      </View>
      <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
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

/** Narrowest the booking search is drawn; below it the filters move to the next line. */
const SEARCH_MIN = 280;

const s = StyleSheet.create({
  grow: { flex: 1 },
  split: { flex: 1, flexDirection: 'row' },
  // Design v1.9 k05: the list a fixed 460 on the left, the calendar (or the detail) takes the rest.
  listPane: { width: 460, borderRightWidth: 1, borderRightColor: light.line, backgroundColor: light.surface },
  pad: { paddingVertical: space.xl, paddingHorizontal: 28, gap: space.md },
  filters: {
    gap: 10,
    paddingVertical: space.md,
    paddingHorizontal: space.lg,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
    backgroundColor: light.surface,
  },
  // A phone gives the search its own line and the two filters wrap under it (never a 100 px field).
  searchRow: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: space.sm },
  search: {
    flexGrow: 1,
    flexBasis: SEARCH_MIN,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.lg,
    borderRadius: radii.input,
    backgroundColor: light.surfaceHigh,
  },
  searchInput: { flex: 1, minHeight: MIN_TOUCH, fontSize: 14, color: light.ink },
  outlined: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.xl,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  outlinedOn: { borderColor: light.brand },
  // flexGrow 0: the chip row keeps its own height in the column.
  chipRow: { flexGrow: 0 },
  chips: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  chip: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    minHeight: CHIP,
    paddingHorizontal: 14,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  chipOn: { backgroundColor: light.primaryTint, borderColor: light.primaryTint },
  dayHead: {
    minHeight: 32,
    lineHeight: 32,
    paddingHorizontal: space.lg,
    backgroundColor: light.surfaceHigh,
  },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingVertical: space.md,
    paddingHorizontal: space.lg,
    minHeight: MIN_TOUCH,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
    backgroundColor: light.surface,
  },
  facts: { fontSize: 12 },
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

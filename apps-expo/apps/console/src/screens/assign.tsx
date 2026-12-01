// 배정 (M2.5): one day's paid jobs against the DODA team leaders. Tap jobs to select them, then give them to a leader
// or take their leader away, swap two leaders' day, and give pool workers to a leader. Each change saves at once and
// every console refetches over the live socket. Listed only while feature.team_app is on (the server answers 404 off).

import { useMemo, useState, type ReactNode } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';

import {
  assignBoard,
  assignJobs,
  isApiError,
  setCrewDay,
  swapLeaders,
  useApi,
  type AssignBoard,
  type BoardJob,
  type BoardLeader,
  type BoardWorker,
} from '@uzipsa/api';
import { addDays, dateLabel, hourLabel, seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, SecondaryButton, StatusPill, TextButton, Txt, light, radii, space, MIN_TOUCH } from '@uzipsa/ui';
import {
  GlassButton,
  GlassDialog,
  GlassHeader,
  SmoothList,
  duration,
  easing,
  elevation,
  enterStyle,
  transition,
  useGlass,
  usePresence,
} from '@uzipsa/ui/src/glass';

import { Loaded, useAdmin, useRun, useWide } from '../kit';

const CARD_H = 60;
const CARD_GAP = space.sm;
const COLUMN_W = 280;
/** Room kept under the board for the floating selection bar, so it never covers the last row. */
const BAR_ROOM = MIN_TOUCH + space.lg * 2;

export type Column = { leader: BoardLeader | null; jobs: BoardJob[] };
type Dialog = { kind: 'assign' } | { kind: 'swap'; from: BoardLeader } | { kind: 'worker'; worker: BoardWorker };

export const leaderName = (l: BoardLeader | undefined | null) => l?.team_name || l?.name || '—';

/** 미배정 first, then each leader with their jobs (the server sends jobs by start hour). */
export function columns(b: AssignBoard): Column[] {
  return [
    { leader: null, jobs: b.jobs.filter((j) => j.leader_id === null) },
    ...b.leaders.map((l) => ({ leader: l, jobs: b.jobs.filter((j) => j.leader_id === l.id) })),
  ];
}

/** Selected jobs still on the board and still movable, with the version the board showed. */
export const picked = (b: AssignBoard, selected: ReadonlySet<string>) =>
  b.jobs.filter((j) => selected.has(j.id) && j.movable);

const DAY_KEYS: Record<string, MessageKey> = {
  pending: 'asgDayPending',
  accepted: 'asgDayAccepted',
  auto_accepted: 'asgDayAccepted',
  rejected: 'asgDayRejected',
};

export default function AssignScreen() {
  const { t } = useT();
  const [day, setDay] = useState(seoulDate());
  const [selected, setSelected] = useState<ReadonlySet<string>>(new Set());
  const board = useAdmin(['assign', day], (api) => assignBoard(api, day));
  const changeDay = (d: string) => {
    setDay(d);
    setSelected(new Set());
  };
  if (board.isError && isApiError(board.error) && board.error.status === 404) {
    return <EmptyState art message={t('asgOff')} />;
  }
  return (
    <View style={s.page}>
      <DayBar day={day} onDay={changeDay} />
      <Loaded query={board}>{(b) => <Board b={b} day={day} selected={selected} setSelected={setSelected} />}</Loaded>
    </View>
  );
}

export function DayBar({ day, onDay }: { day: string; onDay: (d: string) => void }) {
  const { t, lang } = useT();
  const today = seoulDate();
  return (
    <GlassHeader style={s.dayBar}>
      <GlassButton accessibilityLabel={t('asgPrevDay')} onPress={() => onDay(addDays(day, -1))}>
        <Txt variant="title">‹</Txt>
      </GlassButton>
      <Txt weight="700" accessibilityRole="header" style={s.dayText}>
        {day === today ? `${t('cToday')} · ${dateLabel(day, lang)}` : dateLabel(day, lang)}
      </Txt>
      <GlassButton accessibilityLabel={t('asgNextDay')} onPress={() => onDay(addDays(day, 1))}>
        <Txt variant="title">›</Txt>
      </GlassButton>
      <Fade on={day !== today}>
        <SecondaryButton label={t('cToday')} onPress={() => onDay(today)} disabled={day === today} />
      </Fade>
    </GlassHeader>
  );
}

function Board({
  b,
  day,
  selected,
  setSelected,
}: {
  b: AssignBoard;
  day: string;
  selected: ReadonlySet<string>;
  setSelected: (s: ReadonlySet<string>) => void;
}) {
  const { t, error } = useT();
  const api = useApi();
  const wide = useWide();
  const { run, busy } = useRun();
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const jobs = picked(b, selected);
  const toggle = (id: string) => {
    const next = new Set(selected);
    if (!next.delete(id)) next.add(id);
    setSelected(next);
  };
  const failure = (e: unknown) => (isApiError(e, 'booking_changed') ? t('asgChanged') : error(e));
  const save = async (action: () => Promise<unknown>) => {
    const done = await run(action, { done: 'asgSaved', failure });
    // A stale board reloads on failure too (useRun refetches), so the selection starts over either way.
    setSelected(new Set());
    if (done !== undefined) setDialog(null);
  };
  const choose = (leader: string | null) => {
    if (!dialog) return;
    if (dialog.kind === 'assign') void save(() => assignJobs(api, jobs, leader));
    else if (dialog.kind === 'swap' && leader) void save(() => swapLeaders(api, day, dialog.from.id, leader));
    else if (dialog.kind === 'worker') void save(() => setCrewDay(api, day, dialog.worker.id, leader));
  };
  const cols = useMemo(() => columns(b), [b]);
  return (
    <View style={s.grow}>
      <ScrollView contentContainerStyle={s.body}>
        <ScrollView horizontal={wide} contentContainerStyle={wide ? s.columnsWide : s.columns}>
          {cols.map((c) => (
            <JobColumn
              key={c.leader?.id ?? 'none'}
              column={c}
              workers={b.workers.filter((w) => c.leader !== null && w.leader_id === c.leader.id)}
              selected={selected}
              onToggle={toggle}
              // A past day is history: the server refuses a swap (day_past), so the button stays hidden.
              onSwap={
                c.leader && day >= seoulDate()
                  ? () => setDialog({ kind: 'swap', from: c.leader as BoardLeader })
                  : undefined
              }
              wide={wide}
            />
          ))}
        </ScrollView>
        {b.leaders.length === 0 ? <EmptyState message={t('asgNoLeaders')} /> : null}
        <Workers b={b} day={day} onPick={(worker) => setDialog({ kind: 'worker', worker })} />
      </ScrollView>
      <SelectionBar
        count={jobs.length}
        busy={busy}
        onAssign={() => setDialog({ kind: 'assign' })}
        onUnassign={() => void save(() => assignJobs(api, jobs, null))}
        onClear={() => setSelected(new Set())}
      />
      <LeaderDialog b={b} dialog={dialog} busy={busy} onChoose={choose} onClose={() => setDialog(null)} />
    </View>
  );
}

/**
 * Floats over the bottom of the board while jobs are selected and glides away again. It takes no layout space (the
 * board keeps BAR_ROOM free below its content), so selecting the first job never moves a card under the pointer.
 */
function SelectionBar({
  count,
  busy,
  onAssign,
  onUnassign,
  onClear,
}: {
  count: number;
  busy: boolean;
  onAssign: () => void;
  onUnassign: () => void;
  onClear: () => void;
}) {
  const { t } = useT();
  const { reduceMotion } = useGlass();
  const { mounted, phase } = usePresence(count > 0, duration.short);
  // The last count stays on screen while the bar leaves.
  const [shownCount, setShownCount] = useState(count);
  if (count > 0 && count !== shownCount) setShownCount(count);
  if (!mounted) return null;
  return (
    <View style={[s.selection, enterStyle(phase, { translateY: 8 }, reduceMotion, duration.short)]}>
      <Txt weight="700" style={s.grow}>
        {t('asgSelected', { count: shownCount })}
      </Txt>
      <TextButton label={t('asgClear')} onPress={onClear} color={light.inkSoft} disabled={busy} />
      <SecondaryButton label={t('asgUnassign')} onPress={onUnassign} disabled={busy} />
      <SecondaryButton label={t('asgAssignTo')} onPress={onAssign} disabled={busy} />
    </View>
  );
}

function JobColumn({
  column,
  workers,
  selected,
  onToggle,
  onSwap,
  wide,
}: {
  column: Column;
  workers: BoardWorker[];
  selected: ReadonlySet<string>;
  onToggle: (id: string) => void;
  onSwap?: () => void;
  wide: boolean;
}) {
  const { t } = useT();
  const l = column.leader;
  return (
    <View style={[s.column, wide ? { width: COLUMN_W } : null]}>
      <View style={s.columnHead}>
        <View style={s.grow}>
          <Txt weight="700" numberOfLines={1}>
            {l ? leaderName(l) : t('asgUnassigned')}
          </Txt>
          <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
            {[
              t('asgJobCount', { count: column.jobs.length }),
              l && !l.live ? t('asgSuspended') : '',
              ...workers.map((w) => w.name),
            ]
              .filter(Boolean)
              .join(' · ')}
          </Txt>
        </View>
        {l ? (
          <Fade on={l.live && onSwap !== undefined}>
            <TextButton label={t('asgSwap')} onPress={() => onSwap?.()} disabled={!l.live || !onSwap} />
          </Fade>
        ) : null}
      </View>
      {/* The note lies under the rows in a box one card high: the last row folds over it, nothing grows or shrinks. */}
      <View style={s.jobs}>
        <View style={s.none}>
          <Fade on={column.jobs.length === 0}>
            <Txt variant="small" color={light.inkMuted}>
              {t('asgNoJobs')}
            </Txt>
          </Fade>
        </View>
        <SmoothList
          items={column.jobs}
          keyOf={(j) => j.id}
          rowHeight={CARD_H}
          gap={CARD_GAP}
          render={(j) => <JobCard j={j} on={selected.has(j.id)} onPress={() => onToggle(j.id)} />}
        />
      </View>
    </View>
  );
}

export const jobLine = (j: BoardJob, service: (c: string) => string, lang: 'ko' | 'en') =>
  `${hourLabel(j.start_hour, lang)} · ${service(j.service_code)}`;

/** The card's field-progress pill: done, arrived (team app) or started (check-in), else none. */
export const progressPill = (
  j: BoardJob,
): { tone: 'done' | 'requested'; key: 'asgDone' | 'asgArrived' | 'asgStarted' } | null => {
  if (j.status === 3 || j.progress === 'done') return { tone: 'done', key: 'asgDone' };
  if (j.progress === 'arrived') return { tone: 'requested', key: 'asgArrived' };
  if (j.progress === 'started' || j.started) return { tone: 'requested', key: 'asgStarted' };
  return null;
};

function JobCard({ j, on, onPress }: { j: BoardJob; on: boolean; onPress: () => void }) {
  const { t, service, lang } = useT();
  const line = jobLine(j, service, lang);
  const note = j.team_name ? t('asgTeamText', { name: j.team_name }) : '';
  const pill = progressPill(j);
  return (
    <Pressable
      accessibilityRole="checkbox"
      accessibilityLabel={t('asgSelect', { label: `${line}, ${j.number}` })}
      accessibilityState={{ checked: on, disabled: !j.movable }}
      disabled={!j.movable}
      onPress={onPress}
      style={({ hovered }) => [
        s.card,
        on ? s.cardOn : hovered && j.movable ? s.cardHover : null,
        !j.movable ? s.cardFixed : null,
        FADE,
      ]}
    >
      <View style={s.cardTop}>
        <Txt weight="700" numberOfLines={1} style={s.grow}>
          {line}
        </Txt>
        {/* Mounted before the pill exists, so a live step fades in instead of popping. */}
        <View style={[PILL_FADE, { opacity: pill ? 1 : 0 }]}>
          {pill ? <StatusPill tone={pill.tone} label={t(pill.key)} /> : null}
        </View>
      </View>
      <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
        {[j.number, j.area, j.customer_name, note].filter(Boolean).join(' · ')}
      </Txt>
    </Pressable>
  );
}

function Workers({ b, day, onPick }: { b: AssignBoard; day: string; onPick: (w: BoardWorker) => void }) {
  const { t } = useT();
  const past = day < seoulDate();
  const leaders = new Map(b.leaders.map((l) => [l.id, l]));
  return (
    <View style={s.workers}>
      <Txt variant="titleSmall" weight="700" accessibilityRole="header">
        {t('asgWorkers')}
      </Txt>
      {past ? (
        <Txt variant="small" color={light.inkMuted}>
          {t('asgPastDay')}
        </Txt>
      ) : null}
      {b.workers.length === 0 ? <Txt color={light.inkMuted}>{t('asgNoWorkers')}</Txt> : null}
      {b.workers.map((w) => (
        <Pressable
          key={w.id}
          accessibilityRole="button"
          accessibilityState={{ disabled: past }}
          disabled={past}
          onPress={() => onPick(w)}
          style={({ hovered }) => [s.worker, hovered && !past ? s.cardHover : null, FADE]}
        >
          <Txt weight="700" style={s.grow} numberOfLines={1}>
            {w.name}
          </Txt>
          {/* One line: a new answer changes its text, no element pops in beside it. */}
          <Txt color={w.leader_id ? light.ink : light.inkMuted} numberOfLines={1}>
            {[
              w.leader_id ? leaderName(leaders.get(w.leader_id)) : t('asgUnassigned'),
              w.day_status && DAY_KEYS[w.day_status] ? t(DAY_KEYS[w.day_status] as MessageKey) : '',
            ]
              .filter(Boolean)
              .join(' · ')}
          </Txt>
        </Pressable>
      ))}
    </View>
  );
}

/** One leader to pick: for the selected jobs, for a swap partner, or for a worker's day (who may also get none). */
function LeaderDialog({
  b,
  dialog,
  busy,
  onChoose,
  onClose,
}: {
  b: AssignBoard;
  dialog: Dialog | null;
  busy: boolean;
  onChoose: (leader: string | null) => void;
  onClose: () => void;
}) {
  const { t } = useT();
  const [pick, setPick] = useState<string | null | undefined>(undefined);
  const live = b.leaders.filter((l) => l.live && !(dialog?.kind === 'swap' && l.id === dialog.from.id));
  const title =
    dialog?.kind === 'swap'
      ? t('asgSwapTitle', { name: leaderName(dialog.from) })
      : dialog?.kind === 'worker'
        ? t('asgWorkerTitle', { name: dialog.worker.name })
        : t('asgPickLeader');
  const options: { id: string | null; label: string }[] = [
    ...live.map((l) => ({ id: l.id, label: leaderName(l) })),
    ...(dialog?.kind === 'worker' ? [{ id: null, label: t('asgNoLeader') }] : []),
  ];
  const close = () => {
    setPick(undefined);
    onClose();
  };
  return (
    <GlassDialog
      visible={dialog !== null}
      title={title}
      body={dialog?.kind === 'swap' ? t('asgSwapHint') : undefined}
      confirmLabel={dialog?.kind === 'swap' ? t('asgSwap') : t('save')}
      cancelLabel={t('cancel')}
      busy={busy}
      confirmDisabled={pick === undefined}
      onCancel={close}
      onConfirm={() => {
        if (pick !== undefined) onChoose(pick);
        setPick(undefined);
      }}
    >
      <ScrollView style={s.options}>
        {options.length === 0 ? <Txt color={light.inkMuted}>{t('asgNoLeaders')}</Txt> : null}
        {options.map((o) => (
          <Pressable
            key={o.id ?? 'none'}
            accessibilityRole="radio"
            accessibilityState={{ checked: pick === o.id }}
            onPress={() => setPick(o.id)}
            style={[s.option, pick === o.id ? s.cardOn : null, FADE]}
          >
            <Txt weight={pick === o.id ? '700' : undefined}>{o.label}</Txt>
          </Pressable>
        ))}
      </ScrollView>
    </GlassDialog>
  );
}

const FADE = transition(['background-color', 'border-color', 'opacity'], duration.micro);
const PILL_FADE = transition(['opacity'], duration.short, easing.enter);

/** Stays in the layout and fades, so showing or hiding it never moves its neighbours. Hidden: no taps, no reader. */
function Fade({ on, children }: { on: boolean; children: ReactNode }) {
  return (
    <View
      pointerEvents={on ? 'box-none' : 'none'}
      accessibilityElementsHidden={!on}
      importantForAccessibility={on ? 'auto' : 'no-hide-descendants'}
      style={[{ opacity: on ? 1 : 0 }, FADE]}
    >
      {children}
    </View>
  );
}

const s = StyleSheet.create({
  page: { flex: 1 },
  grow: { flex: 1, minWidth: 0 },
  dayBar: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    paddingHorizontal: space.lg,
    minHeight: MIN_TOUCH + space.sm,
  },
  dayText: { minWidth: 140, textAlign: 'center' },
  selection: {
    position: 'absolute',
    left: space.lg,
    right: space.lg,
    bottom: space.lg,
    flexDirection: 'row',
    alignItems: 'center',
    flexWrap: 'wrap',
    gap: space.sm,
    paddingHorizontal: space.lg,
    paddingVertical: space.sm,
    borderRadius: radii.tile,
    borderWidth: 1,
    borderColor: light.brand,
    backgroundColor: light.primaryTint,
    boxShadow: elevation.e2,
  },
  body: { padding: space.lg, paddingBottom: space.lg + BAR_ROOM, gap: space.lg },
  columns: { gap: space.md },
  columnsWide: { gap: space.md, alignItems: 'flex-start' },
  column: {
    gap: space.sm,
    padding: space.md,
    borderRadius: radii.tile,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surfaceHigh,
  },
  columnHead: { flexDirection: 'row', alignItems: 'center', gap: space.sm, minHeight: MIN_TOUCH },
  jobs: { minHeight: CARD_H },
  none: { position: 'absolute', top: 0, left: 0, right: 0, height: CARD_H, justifyContent: 'center' },
  card: {
    height: CARD_H,
    justifyContent: 'center',
    gap: 2,
    paddingHorizontal: space.md,
    borderRadius: radii.tile,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  cardTop: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  cardOn: { backgroundColor: light.primaryTint, borderColor: light.brand },
  cardHover: { backgroundColor: light.surfaceHigh },
  // Can't move: a quieter fill plus the status pill; no dimming, the text keeps its contrast.
  cardFixed: { backgroundColor: light.surfaceHigh },
  workers: { gap: space.sm },
  worker: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.md,
    borderRadius: radii.tile,
    backgroundColor: light.surface,
    borderWidth: 1,
    borderColor: light.line,
  },
  options: { maxHeight: 360 },
  option: {
    minHeight: MIN_TOUCH,
    justifyContent: 'center',
    paddingHorizontal: space.md,
    borderRadius: radii.tile,
    borderWidth: 1,
    borderColor: 'transparent',
    marginBottom: space.xs,
  },
});

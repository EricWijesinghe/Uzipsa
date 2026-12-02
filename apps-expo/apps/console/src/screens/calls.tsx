// 상담 전화 (M4.2, feature.call_desk): the call desk in the console. 실시간: calls not ended yet (the vendors only say a
// call was answered when it ends, so a live call reads 통화 진행 중); the board refetches on every call event of the
// staff topic and its rows grow in and fold away. 통화 기록: search by number,
// memo words, result, dates or my own desk; a call opens its rings, the memo (saved against the revision it started
// from) and every earlier memo text. 통계 and 예약 연결 live in call-stats.tsx.

import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { StyleSheet, View, useWindowDimensions } from 'react-native';

import {
  adminFeatures,
  callDetail,
  callLog,
  deskPhones,
  fixCallAttribution,
  isApiError,
  liveCalls,
  saveCallMemo,
  useApi,
  useSession,
  virtualNumbers,
  type CallDetail,
  type CallFilter,
  type CallRing,
  type CallRow,
  type CallStatus,
} from '@uzipsa/api';
import { formatKoreanPhone, seoulDate, timeLabel } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { EmptyState, FilterChips, SecondaryButton, StatusPill, TextButton, Txt, light, space } from '@uzipsa/ui';
import { SmoothList } from '@uzipsa/ui/src/glass';

import {
  Card,
  LabeledField,
  Loaded,
  MoreButton,
  Muted,
  Reveal,
  Screen,
  Swap,
  ToggleRow,
  adminKey,
  useAdmin,
  useAdminPages,
  useLast,
  useRun,
} from '../kit';
import { CallAttribution, CallStatsView } from './call-stats';
import { rangeFor, type RangeKey } from './crew';

type Tab = 'live' | 'log' | 'stats' | 'attribution';
type StatusChip = CallStatus | 'all';

const STATUS: Record<CallStatus, { key: MessageKey; tone: 'consult' | 'paid' | 'cancelled' | 'done' }> = {
  ringing: { key: 'clRinging', tone: 'consult' },
  answered: { key: 'clAnswered', tone: 'paid' },
  missed: { key: 'clMissed', tone: 'cancelled' },
  unknown: { key: 'clUnknown', tone: 'done' },
};
/** One board row at font scale 1: three single lines (24 + 19 + 44 + gaps) with room to spare. Fixed per scale, so
 * rows can glide in and out (SmoothList). */
export const LIVE_ROW = 100;
/** Search waits this long after the last keystroke. */
export const SEARCH_DELAY_MS = 300;

/** The board row height at this font scale; larger text never makes rows overlap. */
export const liveRowHeight = (fontScale: number) => Math.ceil(LIVE_ROW * Math.max(1, fontScale));

/** `value` once it has stopped changing for `ms`. */
function useSettled<T>(value: T, ms: number): T {
  const [settled, setSettled] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setSettled(value), ms);
    return () => clearTimeout(timer);
  }, [value, ms]);
  return settled;
}

/** The caller as staff read it; a withheld number says so. */
export const callerText = (t: T, caller: string | null) => (caller ? formatKoreanPhone(caller) : t('clWithheld'));

/** "도다청소 · 광주 북구 · 네이버 · 050-1111-2222": what the 050 number advertises. */
export function callLine(
  c: Pick<CallRow, 'brand_name' | 'region_name' | 'district' | 'inflow_source_name' | 'virtual_number'>,
) {
  return [
    c.brand_name,
    [c.region_name, c.district].filter(Boolean).join(' '),
    c.inflow_source_name,
    c.virtual_number ? formatKoreanPhone(c.virtual_number) : '',
  ]
    .filter(Boolean)
    .join(' · ');
}

/** "1번 김상담 → 2번": the desks a call rang on, in order. */
export const ringLine = (rings: readonly CallRing[]) =>
  rings.map((r) => [r.label || formatKoreanPhone(r.number), r.staff_name].filter(Boolean).join(' ')).join(' → ');

export default function CallsScreen() {
  const { t } = useT();
  const switches = useAdmin(['features'], adminFeatures);
  const features = switches.data;
  const [tab, setTab] = useState<Tab>('live');
  // Nothing loads before the switch is known: off, every call desk route answers 404.
  if (features === undefined) return <Loaded query={switches}>{() => null}</Loaded>;
  if (features.features?.call_desk !== true) return <EmptyState art message={t('clOff')} />;
  return (
    <View style={s.page}>
      <FilterChips
        options={[
          { key: 'live' as Tab, label: t('clTabLive') },
          { key: 'log' as Tab, label: t('clTabLog') },
          { key: 'stats' as Tab, label: t('clTabStats') },
          { key: 'attribution' as Tab, label: t('clTabAttribution') },
        ]}
        value={tab}
        onChange={setTab}
      />
      <Swap
        fill
        value={tab}
        render={(v) =>
          v === 'live' ? <Live /> : v === 'log' ? <Log /> : v === 'stats' ? <CallStatsView /> : <CallAttribution />
        }
      />
    </View>
  );
}

function MyDesk() {
  const { t } = useT();
  const { subject } = useSession();
  const phones = useAdmin(['call-desk', 'phones'], deskPhones).data?.items ?? [];
  const mine = phones.filter((p) => p.staff_id !== null && p.staff_id === subject);
  if (mine.length === 0) return <Muted>{t('clNoDesk')}</Muted>;
  return (
    <Muted>
      {t('clMyDesk', {
        phones: mine.map((p) => [p.label, formatKoreanPhone(p.number)].filter(Boolean).join(' ')).join(', '),
      })}
    </Muted>
  );
}

function Live() {
  const { t } = useT();
  const board = useAdmin(['calls', 'live'], liveCalls);
  const [open, setOpen] = useState<number | null>(null);
  const shown = useLast(open);
  const rowHeight = liveRowHeight(useWindowDimensions().fontScale);
  return (
    <Screen>
      <MyDesk />
      <Card title={t('clLiveTitle')}>
        <Loaded query={board}>
          {(d) => (
            <>
              <Reveal show={d.items.length === 0}>
                <Muted>{t('clLiveEmpty')}</Muted>
              </Reveal>
              <SmoothList
                items={d.items}
                keyOf={(c) => String(c.id)}
                rowHeight={rowHeight}
                gap={space.sm}
                render={(c) => <LiveRow call={c} height={rowHeight} onOpen={() => setOpen(c.id)} />}
              />
            </>
          )}
        </Loaded>
      </Card>
      <Reveal show={open !== null}>
        {shown !== null ? <CallPanel id={shown} onClose={() => setOpen(null)} /> : null}
      </Reveal>
    </Screen>
  );
}

function LiveRow({ call: c, height, onOpen }: { call: CallRow; height: number; onOpen: () => void }) {
  const { t, lang } = useT();
  const st = STATUS[c.status];
  const who = ringLine(c.rings ?? []);
  return (
    <View style={[s.live, { height }, c.at_my_desk ? s.liveMine : null]}>
      <View style={s.line}>
        <StatusPill tone={st.tone} label={t(st.key)} />
        <Txt weight="700" numberOfLines={1} style={s.grow}>
          {callerText(t, c.caller)}
        </Txt>
        <Muted>{timeLabel(c.started_at, lang)}</Muted>
      </View>
      <Txt variant="small" numberOfLines={1}>
        {[callLine(c), c.earlier_calls ? t('clEarlier', { count: c.earlier_calls }) : ''].filter(Boolean).join(' · ')}
      </Txt>
      <View style={s.line}>
        <Txt variant="small" color={light.inkMuted} numberOfLines={1} style={s.grow}>
          {[who, c.memo ?? ''].filter(Boolean).join(' · ')}
        </Txt>
        <TextButton label={t('clOpen')} onPress={onOpen} />
      </View>
    </View>
  );
}

function Log() {
  const { t } = useT();
  const [caller, setCaller] = useState('');
  const [q, setQ] = useState('');
  const [status, setStatus] = useState<StatusChip>('all');
  const [mine, setMine] = useState(false);
  const [range, setRange] = useState<RangeKey | 'all'>('all');
  const [open, setOpen] = useState<number | null>(null);
  const shown = useLast(open);
  const digits = useSettled(caller.replace(/\D/g, ''), SEARCH_DELAY_MS);
  const words = useSettled(q.trim(), SEARCH_DELAY_MS);
  const [from, to] = range === 'all' ? [undefined, undefined] : rangeFor(range, seoulDate());
  const filter: CallFilter = {
    caller: digits.length >= 3 ? digits : undefined,
    q: words || undefined,
    status: status === 'all' ? undefined : status,
    from,
    to,
    mine,
  };
  const pages = useAdminPages(['calls', 'log', filter], (api, cursor) =>
    callLog(api, { ...filter, before: cursor ? Number(cursor) : undefined }).then((r) => ({
      items: r.items,
      next: r.next === null ? null : String(r.next),
    })),
  );
  return (
    <Screen>
      <View style={s.filters}>
        <View style={s.grow}>
          <LabeledField label={t('clSearchCaller')} value={caller} onChangeText={setCaller} keyboardType="phone-pad" />
        </View>
        <View style={s.grow}>
          <LabeledField label={t('clSearchMemo')} value={q} onChangeText={setQ} />
        </View>
      </View>
      <FilterChips
        inset={0}
        options={[
          { key: 'all' as StatusChip, label: t('clAll') },
          ...(Object.keys(STATUS) as CallStatus[]).map((k) => ({ key: k as StatusChip, label: t(STATUS[k].key) })),
        ]}
        value={status}
        onChange={setStatus}
      />
      <FilterChips
        inset={0}
        options={[
          { key: 'all' as const, label: t('clAllDates') },
          { key: '7d' as const, label: t('crwRange7') },
          { key: 'month' as const, label: t('crwRangeMonth') },
          { key: 'last_month' as const, label: t('crwRangeLastMonth') },
        ]}
        value={range}
        onChange={setRange}
      />
      <ToggleRow label={t('clMine')} value={mine} onChange={setMine} />
      <Card>
        <Swap
          value={pages.isPending ? 'loading' : pages.rows.length === 0 ? 'empty' : 'rows'}
          render={(v) =>
            v === 'loading' ? (
              <Muted>{t('loading')}</Muted>
            ) : v === 'empty' ? (
              <Muted>{t('clLogEmpty')}</Muted>
            ) : (
              pages.rows.map((c) => (
                <LogRow key={c.id} call={c} onOpen={() => setOpen(c.id)} selected={open === c.id} />
              ))
            )
          }
        />
        <MoreButton pages={pages} />
      </Card>
      <Reveal show={open !== null}>
        {shown !== null ? <CallPanel id={shown} onClose={() => setOpen(null)} /> : null}
      </Reveal>
    </Screen>
  );
}

function LogRow({ call: c, onOpen, selected }: { call: CallRow; onOpen: () => void; selected: boolean }) {
  const { t, lang } = useT();
  const st = STATUS[c.status];
  return (
    <View style={[s.log, selected ? s.liveMine : null]}>
      <View style={s.line}>
        <StatusPill tone={st.tone} label={t(st.key)} />
        <Txt weight="700" style={s.grow}>
          {callerText(t, c.caller)}
        </Txt>
        <Muted>{`${c.started_at.slice(0, 10)} ${timeLabel(c.started_at, lang)}`}</Muted>
      </View>
      <Muted>{[callLine(c), c.answered_by_name ?? ''].filter(Boolean).join(' · ')}</Muted>
      {c.memo ? <Txt numberOfLines={2}>{c.memo}</Txt> : null}
      <View style={s.line}>
        <TextButton label={t('clOpen')} onPress={onOpen} />
      </View>
    </View>
  );
}

/** One call: where it rang, the memo editor and every earlier memo text. */
export function CallPanel({ id, onClose }: { id: number; onClose: () => void }) {
  const { t, lang } = useT();
  const detail = useAdmin(['calls', 'detail', id], (api) => callDetail(api, id));
  return (
    <Card title={t('clDetailTitle')} right={<TextButton label={t('close')} onPress={onClose} />}>
      <Loaded query={detail}>
        {(c) => (
          <>
            <Txt weight="700">{callerText(t, c.caller)}</Txt>
            <Muted>{callLine(c)}</Muted>
            <Muted>
              {[
                `${c.started_at.slice(0, 10)} ${timeLabel(c.started_at, lang)}`,
                t(STATUS[c.status].key),
                c.in_duration_sec ? t('clSeconds', { n: c.in_duration_sec }) : '',
              ]
                .filter(Boolean)
                .join(' · ')}
            </Muted>
            {c.rings.length > 0 ? <Muted>{t('clRang', { desks: ringLine(c.rings) })}</Muted> : null}
            <AttributionFix key={`fix-${c.id}`} call={c} />
            <MemoEditor key={c.id} id={c.id} memo={c.memo ?? ''} revision={c.memo_revision ?? 0} />
            {c.memo_history.length > 1 ? (
              <View style={s.history}>
                <Txt variant="label" color={light.inkSoft}>
                  {t('clHistory')}
                </Txt>
                {c.memo_history.slice(1).map((h) => (
                  <View key={h.revision} style={s.revision}>
                    <Muted>
                      {[
                        `#${h.revision}`,
                        h.written_by_name ?? '',
                        `${h.written_at.slice(0, 10)} ${timeLabel(h.written_at, lang)}`,
                      ]
                        .filter(Boolean)
                        .join(' · ')}
                    </Muted>
                    <Txt>{h.body}</Txt>
                  </View>
                ))}
              </View>
            ) : null}
          </>
        )}
      </Loaded>
    </Card>
  );
}

/** Plan 2.2: staff correct the brand or who answered; the server marks it manual so a later CDR or ring keeps it. */
function AttributionFix({ call: c }: { call: CallDetail }) {
  const { t } = useT();
  const api = useApi();
  const queryClient = useQueryClient();
  const { subject } = useSession();
  const { run, busy } = useRun();
  const [open, setOpen] = useState(false);
  const lists = useAdmin(['call-desk', 'numbers'], virtualNumbers, open);
  const current = (lists.data?.brands ?? []).find((b) => b.name === c.brand_name);
  const [brand, setBrand] = useState<string | null>(null);
  const [who, setWho] = useState<string | null>(null);
  const people = new Map<string, string>([['', t('clNobody')]]);
  if (c.answered_by) people.set(c.answered_by, c.answered_by_name ?? t('clMe'));
  for (const r of c.rings) if (r.staff_id && r.staff_name) people.set(r.staff_id, r.staff_name);
  if (subject) people.set(subject, people.get(subject) ?? t('clMe'));
  const save = async () => {
    const r = await run(
      () =>
        fixCallAttribution(api, c.id, {
          brand_id: brand === null ? undefined : Number(brand),
          answered_by: who ?? undefined,
        }),
      { done: 'cSaved' },
    );
    if (r) {
      queryClient.setQueryData(adminKey('calls', 'detail', c.id), r);
      setBrand(null);
      setWho(null);
      setOpen(false);
    }
  };
  return (
    <>
      <View style={s.line}>
        <TextButton label={t('clFix')} onPress={() => setOpen(!open)} />
      </View>
      <Reveal show={open}>
        <Txt variant="label" color={light.inkSoft}>
          {t('clFixBrand')}
        </Txt>
        <FilterChips
          inset={0}
          wrap
          options={(lists.data?.brands ?? []).map((b) => ({ key: String(b.id), label: b.name }))}
          value={brand ?? (current ? String(current.id) : '')}
          onChange={setBrand}
        />
        <Txt variant="label" color={light.inkSoft}>
          {t('clFixAnswered')}
        </Txt>
        <FilterChips
          inset={0}
          wrap
          options={[...people].map(([key, label]) => ({ key, label }))}
          value={who ?? c.answered_by ?? ''}
          onChange={setWho}
        />
        <View style={s.line}>
          <SecondaryButton
            label={t('save')}
            onPress={() => void save()}
            disabled={busy || (brand === null && who === null)}
          />
        </View>
      </Reveal>
    </>
  );
}

/**
 * Saves against the revision the text was started from. While untouched it follows the saved memo (the board refetches
 * on every call event); a draft is kept, and if someone saved in between the server refuses it and says so: the editor
 * then shows their text and moves its base to it, so the next save is a choice made after seeing it, never a loop of
 * refusals and never an unseen overwrite.
 */
function MemoEditor({ id, memo, revision }: { id: number; memo: string; revision: number }) {
  const { t } = useT();
  const api = useApi();
  const queryClient = useQueryClient();
  const { run, busy } = useRun();
  const [text, setText] = useState(memo);
  const [base, setBase] = useState({ memo, revision });
  const [newer, setNewer] = useState<string | null>(null);
  if (base.revision < revision && text === base.memo) {
    setBase({ memo, revision });
    setText(memo);
  }
  const rebase = (now: CallDetail) => {
    queryClient.setQueryData(adminKey('calls', 'detail', id), now);
    setBase({ memo: now.memo ?? '', revision: now.memo_revision ?? 0 });
  };
  const save = async () => {
    const r = await run(
      async () => {
        try {
          return await saveCallMemo(api, id, text, base.revision);
        } catch (e) {
          if (isApiError(e, 'memo_changed')) {
            const now = await callDetail(api, id);
            rebase(now);
            setNewer(now.memo ?? '');
          }
          throw e;
        }
      },
      {
        done: 'clMemoSaved',
        failure: (e) => (isApiError(e, 'memo_changed') ? t('clMemoChanged') : null),
      },
    );
    if (r) {
      rebase(r);
      setText(r.memo ?? '');
      setNewer(null);
    }
  };
  const shownNewer = useLast(newer);
  return (
    <>
      <LabeledField label={t('clMemo')} value={text} onChangeText={setText} multiline maxLength={2000} />
      <Reveal show={newer !== null}>
        <Muted>{t('clMemoNewer', { memo: shownNewer ?? '' })}</Muted>
      </Reveal>
      <Reveal show={text.trim() !== base.memo.trim()}>
        <View style={s.line}>
          <SecondaryButton label={t('clMemoSave')} onPress={() => void save()} disabled={busy} />
        </View>
      </Reveal>
    </>
  );
}

const s = StyleSheet.create({
  page: { flex: 1 },
  grow: { flex: 1, minWidth: 0 },
  line: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  filters: { flexDirection: 'row', gap: space.md, flexWrap: 'wrap' },
  live: {
    height: LIVE_ROW,
    justifyContent: 'center',
    gap: space.xs,
    paddingHorizontal: space.md,
    borderRadius: 12,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  liveMine: { borderColor: light.brand, backgroundColor: light.primaryTint },
  log: {
    gap: space.xs,
    paddingVertical: space.md,
    paddingHorizontal: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  history: { gap: space.sm, paddingTop: space.sm },
  revision: { gap: space.xs, paddingLeft: space.md, borderLeftWidth: 2, borderLeftColor: light.line },
});

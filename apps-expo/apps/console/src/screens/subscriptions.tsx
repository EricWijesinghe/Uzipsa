// 정기 청소 구독 (M5.2c, from the previous console): every customer's regular cleaning, filtered by status. An admin
// pauses or resumes one, or changes its schedule, on the customer's behalf; the server audits each change and keeps
// tomorrow's visit when the schedule moves.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminSubscriptionEdit,
  adminSubscriptions,
  adminSubscriptionToggle,
  useApi,
  type AdminSubscription,
  type SubSchedule,
  type SubStatus,
} from '@uzipsa/api';
import { hourLabel } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, TextButton, Txt, light, space } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, DialogScroll, Loaded, Muted, Reveal, Screen, useAdmin, useRun } from '../kit';

const STATUS_KEYS: Record<SubStatus, MessageKey> = {
  active: 'subStatusActive',
  paused: 'subStatusPaused',
  cancelled: 'subStatusCancelled',
};
const CADENCE_KEYS: Record<number, MessageKey> = { 1: 'subWeekly', 2: 'subBiweekly', 4: 'subEvery4Weeks' };
const WEEKDAY_KEYS: readonly MessageKey[] = [
  'cgWeekdayMon',
  'cgWeekdayTue',
  'cgWeekdayWed',
  'cgWeekdayThu',
  'cgWeekdayFri',
  'cgWeekdaySat',
  'cgWeekdaySun',
];
/** The start hours the server takes for standard visits (`STANDARD_SLOTS`). */
export const SUB_HOURS = [8, 9, 13, 14] as const;
/** The server returns at most this many rows (`ADMIN_LIST_LIMIT`), newest first. */
const SUB_LIST_CAP = 200;

export const cadenceLabel = (t: T, weeks: number) => t(CADENCE_KEYS[weeks] ?? 'subEvery4Weeks');

/** A row's two lines: service · cadence, then status · weekday · hour. */
export const subLines = (t: T, service: (code: string) => string, sub: AdminSubscription, lang: 'ko' | 'en') => [
  `${service(sub.service_code)} · ${cadenceLabel(t, sub.cadence_weeks)}`,
  [t(STATUS_KEYS[sub.status]), t(WEEKDAY_KEYS[sub.weekday] ?? 'cgWeekdaySun'), hourLabel(sub.start_hour, lang)].join(
    ' · ',
  ),
];

/** Paused ones resume; anything else pauses. */
export const toggleAction = (sub: AdminSubscription) => (sub.status === 'paused' ? 'resume' : 'pause');

export default function SubscriptionsScreen() {
  const { t, service, lang } = useT();
  const [status, setStatus] = useState<SubStatus | ''>('');
  // The last edited row stays mounted so the dialog fades out; `opened` gives each opening a fresh draft.
  const [editing, setEditing] = useState<AdminSubscription | null>(null);
  const [opened, setOpened] = useState(0);
  const [open, setOpen] = useState(false);
  const edit = (sub: AdminSubscription) => {
    setEditing(sub);
    setOpened(opened + 1);
    setOpen(true);
  };
  const rows = useAdmin(['subscriptions', status], (api) => adminSubscriptions(api, status || null));
  return (
    <Screen>
      <FilterChips
        inset={0}
        options={[
          { key: '' as const, label: t('cAllStatus') },
          ...(Object.keys(STATUS_KEYS) as SubStatus[]).map((k) => ({ key: k, label: t(STATUS_KEYS[k]) })),
        ]}
        value={status}
        onChange={setStatus}
      />
      <Loaded query={rows}>
        {(list) => (
          <Card>
            <Reveal show={list.length === 0}>
              <Muted>{t('subListEmpty')}</Muted>
            </Reveal>
            {list.map((sub) => (
              <SubRow key={sub.id} sub={sub} lines={subLines(t, service, sub, lang)} onEdit={() => edit(sub)} />
            ))}
            <Reveal show={list.length >= SUB_LIST_CAP}>
              <Muted>{t('subListCapped')}</Muted>
            </Reveal>
          </Card>
        )}
      </Loaded>
      {editing ? <ScheduleDialog key={opened} sub={editing} visible={open} onClose={() => setOpen(false)} /> : null}
    </Screen>
  );
}

function SubRow({ sub, lines, onEdit }: { sub: AdminSubscription; lines: string[]; onEdit: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const action = toggleAction(sub);
  return (
    <View style={s.row}>
      <View style={s.grow}>
        <Txt weight="700">{lines[0]}</Txt>
        <Muted>{lines[1] ?? ''}</Muted>
      </View>
      <Reveal show={sub.status !== 'cancelled'}>
        <View style={s.buttons}>
          <TextButton label={t('cgSubEdit')} onPress={onEdit} />
          <TextButton
            label={t(action === 'resume' ? 'subResume' : 'subPause')}
            disabled={busy}
            onPress={() => void run(() => adminSubscriptionToggle(api, sub.id, action))}
          />
        </View>
      </Reveal>
    </View>
  );
}

function ScheduleDialog({ sub, visible, onClose }: { sub: AdminSubscription; visible: boolean; onClose: () => void }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [draft, setDraft] = useState<SubSchedule>({
    cadence_weeks: sub.cadence_weeks,
    weekday: sub.weekday,
    start_hour: sub.start_hour,
  });
  const save = async () => {
    const ok = await run(() => adminSubscriptionEdit(api, sub.id, draft), { done: 'cSaved' });
    if (ok !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('cgSubEdit')}
      body={t('cgSubEditHint')}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void save()}
    >
      <DialogScroll>
        <Txt weight="700">{t('cgSubCadence')}</Txt>
        <FilterChips
          inset={0}
          wrap
          options={[1, 2, 4].map((w) => ({ key: String(w), label: cadenceLabel(t, w) }))}
          value={String(draft.cadence_weeks)}
          onChange={(w) => setDraft({ ...draft, cadence_weeks: Number(w) })}
        />
        <Txt weight="700">{t('cgSubWeekday')}</Txt>
        <FilterChips
          inset={0}
          wrap
          options={WEEKDAY_KEYS.map((k, i) => ({ key: String(i), label: t(k) }))}
          value={String(draft.weekday)}
          onChange={(d) => setDraft({ ...draft, weekday: Number(d) })}
        />
        <Txt weight="700">{t('cgSubStartHour')}</Txt>
        <FilterChips
          inset={0}
          wrap
          options={SUB_HOURS.map((h) => ({ key: String(h), label: hourLabel(h, lang) }))}
          value={String(draft.start_hour)}
          onChange={(h) => setDraft({ ...draft, start_hour: Number(h) })}
        />
      </DialogScroll>
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1, gap: 2 },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    flexWrap: 'wrap',
    gap: space.md,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md },
});

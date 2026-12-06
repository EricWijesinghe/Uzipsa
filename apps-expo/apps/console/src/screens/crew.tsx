// 팀 (M3.5, feature.team_app): the office side of the team app. 통계: each team leader's jobs, revenue, ratings and
// on-time arrivals over a range, with the totals. 채팅: every leader's and worker's thread with the office (answered as
// any thread). 공지: notices for leaders, workers or both; admins write them, the crews in the audience get a push.

import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  createCrewNotice,
  crewNotices,
  crewThreads,
  deleteCrewNotice,
  officeTeamStats,
  updateCrewNotice,
  useApi,
  useSession,
  type CrewAudience,
  type CrewNotice,
  type CrewNoticeInput,
  type CrewTally,
  type CrewThread,
} from '@uzipsa/api';
import { addDays, seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import {
  EmptyState,
  FilterChips,
  InfoRow,
  ListRow,
  SecondaryButton,
  StatusPill,
  TextButton,
  Txt,
  light,
  space,
} from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Loaded, Muted, Screen, ToggleRow, useAdmin, useDetailOpen, useRun, useWide } from '../kit';
import { isAdmin } from '../nav';
import { Table, Td, Tr } from './table';
import { previewText, ThreadView } from './inbox';

type Tab = 'stats' | 'chat' | 'notices';
export type RangeKey = '7d' | 'month' | 'last_month';

/** [from, to] visit dates for a range chip, from today's Seoul date (YYYY-MM-DD); never more than 62 days. */
export function rangeFor(key: RangeKey, today: string): [string, string] {
  const monthStart = `${today.slice(0, 8)}01`;
  if (key === '7d') return [addDays(today, -6), today];
  if (key === 'month') return [monthStart, today];
  const lastEnd = addDays(monthStart, -1);
  return [`${lastEnd.slice(0, 8)}01`, lastEnd];
}

/** Rating, on-time and done lines of a tally, with a dash while nothing was measured. */
export function tallyLines(t: T, x: CrewTally) {
  return {
    done: t('crwJobsDone', { done: x.jobs_done, assigned: x.jobs_assigned }),
    rating:
      x.rating_avg === null
        ? t('crwNone')
        : t('crwRatingValue', { avg: x.rating_avg.toFixed(1), count: x.rating_count }),
    onTime:
      x.on_time_rate === null
        ? t('crwNone')
        : t('crwOnTimeValue', { rate: Math.round(x.on_time_rate * 100), onTime: x.on_time, checkedIn: x.checked_in }),
  };
}

const AUDIENCE_KEYS: Record<CrewAudience, MessageKey> = {
  all: 'crwAudAll',
  leaders: 'crwAudLeaders',
  workers: 'crwAudWorkers',
};

export default function CrewScreen() {
  const { t } = useT();
  const features = useAdmin(['features'], adminFeatures).data;
  const [tab, setTab] = useState<Tab>('stats');
  if (features && features.features?.team_app !== true) return <EmptyState art message={t('crwOff')} />;
  return (
    <View style={s.page}>
      <FilterChips
        options={[
          { key: 'stats' as Tab, label: t('crwTabStats') },
          { key: 'chat' as Tab, label: t('crwTabChat') },
          { key: 'notices' as Tab, label: t('crwTabNotices') },
        ]}
        value={tab}
        onChange={setTab}
      />
      {tab === 'stats' ? <Stats /> : tab === 'chat' ? <Chat /> : <Notices />}
    </View>
  );
}

function Stats() {
  const { t, won } = useT();
  const [range, setRange] = useState<RangeKey>('7d');
  const [from, to] = rangeFor(range, seoulDate());
  const stats = useAdmin(['team-stats', from, to], (api) => officeTeamStats(api, from, to));
  return (
    <Screen>
      <FilterChips
        inset={0}
        options={[
          { key: '7d' as RangeKey, label: t('crwRange7') },
          { key: 'month' as RangeKey, label: t('crwRangeMonth') },
          { key: 'last_month' as RangeKey, label: t('crwRangeLastMonth') },
        ]}
        value={range}
        onChange={setRange}
      />
      <Muted>{t('crwRangeLabel', { from, to })}</Muted>
      <Loaded query={stats}>
        {(d) => {
          const total = tallyLines(t, d.totals);
          return (
            <>
              <Card title={t('crwTotals')}>
                <InfoRow label={t('crwRevenue')} value={won(d.totals.revenue)} strong />
                <InfoRow label={t('crwTabStats')} value={total.done} />
                <InfoRow label={t('crwRating')} value={total.rating} />
                <InfoRow label={t('crwOnTime')} value={total.onTime} />
                {d.totals.jobs_cancelled > 0 ? (
                  <Muted>{t('crwCancelled', { count: d.totals.jobs_cancelled })}</Muted>
                ) : null}
              </Card>
              {/* One row per team under named columns; a phone scrolls the table sideways instead of cutting cells. */}
              {d.leaders.length === 0 ? (
                <Card>
                  <Muted>{t('asgNoLeaders')}</Muted>
                </Card>
              ) : (
                <Table>
                  <Tr head>
                    <Td head flex={2}>
                      {t('crwTeam')}
                    </Td>
                    <Td head flex={2}>
                      {t('crwTabStats')}
                    </Td>
                    <Td head flex={2}>
                      {t('crwRevenue')}
                    </Td>
                    <Td head flex={2}>
                      {t('crwRating')}
                    </Td>
                    <Td head flex={2}>
                      {t('crwOnTime')}
                    </Td>
                  </Tr>
                  {d.leaders.map((l) => {
                    const x = tallyLines(t, l);
                    return (
                      <Tr key={l.id}>
                        <Td flex={2} strong>
                          {l.team_name || l.name || t('nameNone')}
                        </Td>
                        <Td flex={2} muted>
                          {x.done}
                        </Td>
                        <Td flex={2}>{won(l.revenue)}</Td>
                        <Td flex={2} muted>
                          {x.rating}
                        </Td>
                        <Td flex={2} muted>
                          {x.onTime}
                        </Td>
                      </Tr>
                    );
                  })}
                </Table>
              )}
            </>
          );
        }}
      </Loaded>
    </Screen>
  );
}

/** "팀장 · 1팀" / "작업자": who a crew thread belongs to. */
const whoLine = (t: T, th: CrewThread) =>
  [t(th.role === 'worker' ? 'crwWorker' : 'crwLeader'), th.team_name].filter(Boolean).join(' · ');

function Chat() {
  const labels = useT();
  const { t } = labels;
  const wide = useWide();
  const threads = useAdmin(['crew-threads'], crewThreads);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const current = threads.data?.find((th) => th.id === selectedId) ?? null;
  useDetailOpen(!wide && current !== null);
  const view = (th: CrewThread, back?: () => void) => (
    <ThreadView
      key={th.id}
      thread={th}
      onBack={back}
      title={th.person_name || t('nameNone')}
      subtitle={whoLine(t, th)}
    />
  );
  if (!wide && current) return view(current, () => setSelectedId(null));
  const list = (
    <Loaded query={threads}>
      {(rows) =>
        rows.length === 0 ? (
          <EmptyState message={t('crwNoThreads')} />
        ) : (
          <View>
            {rows.map((th) => (
              <ListRow
                key={th.id}
                title={`${th.person_name || t('nameNone')} · ${whoLine(t, th)}`}
                subtitle={previewText(labels, th.last_message)}
                selected={th.id === selectedId}
                onPress={() => setSelectedId(th.id)}
                trailing={th.unread_staff ? <StatusPill tone="requested" label={String(th.unread_staff)} /> : undefined}
              />
            ))}
          </View>
        )
      }
    </Loaded>
  );
  if (!wide) return <View style={s.grow}>{list}</View>;
  return (
    <View style={s.split}>
      <View style={s.listPane}>{list}</View>
      <View style={s.grow}>{current ? view(current) : <EmptyState message={t('crwPickThread')} />}</View>
    </View>
  );
}

const BLANK: CrewNoticeInput = { audience: 'all', title: '', body: '', pinned: false, active: true };
type Editing = { id: number | null; input: CrewNoticeInput };

function Notices() {
  const { t } = useT();
  const { role } = useSession();
  const admin = isAdmin(role);
  const notices = useAdmin(['crew-notices'], crewNotices);
  const [editing, setEditing] = useState<Editing | null>(null);
  const edit = (n: CrewNotice) =>
    setEditing({
      id: n.id,
      input: { audience: n.audience, title: n.title, body: n.body, pinned: n.pinned, active: n.active },
    });
  return (
    <Screen>
      {admin ? (
        <View style={s.buttons}>
          <SecondaryButton label={t('crwNoticeNew')} onPress={() => setEditing({ id: null, input: BLANK })} />
        </View>
      ) : (
        <Muted>{t('crwAdminWrites')}</Muted>
      )}
      <Card>
        <Loaded query={notices}>
          {(rows) =>
            rows.length === 0 ? (
              <Muted>{t('crwNoNotices')}</Muted>
            ) : (
              <>
                {rows.map((n) => (
                  <NoticeRow key={n.id} n={n} onPress={admin ? () => edit(n) : undefined} />
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
      <NoticeDialog editing={editing} onClose={() => setEditing(null)} />
    </Screen>
  );
}

function NoticeRow({ n, onPress }: { n: CrewNotice; onPress?: () => void }) {
  const { t } = useT();
  const tags = [n.pinned ? t('crwPinnedTag') : '', n.active ? '' : t('crwHiddenTag')].filter(Boolean).join(' · ');
  return (
    <Pressable
      accessibilityRole={onPress ? 'button' : undefined}
      disabled={!onPress}
      onPress={onPress}
      style={s.notice}
    >
      <Txt weight="700">{n.title}</Txt>
      <Muted>{[t(AUDIENCE_KEYS[n.audience]), n.created_at.slice(0, 10), tags].filter(Boolean).join(' · ')}</Muted>
      <Txt numberOfLines={3}>{n.body}</Txt>
    </Pressable>
  );
}

function NoticeDialog({ editing, onClose }: { editing: Editing | null; onClose: () => void }) {
  const held = useHeld(editing);
  return held ? <NoticeForm key={held.id ?? 'new'} visible={editing !== null} start={held} onClose={onClose} /> : null;
}

function NoticeForm({ visible, start, onClose }: { visible: boolean; start: Editing; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [v, setV] = useState(start.input);
  const [asking, setAsking] = useState(false);
  const set = (patch: Partial<CrewNoticeInput>) => setV({ ...v, ...patch });
  const save = async () => {
    const id = start.id;
    const body = { ...v, title: v.title.trim(), body: v.body.trim() };
    const ok = await run(() => (id === null ? createCrewNotice(api, body) : updateCrewNotice(api, id, body)), {
      done: 'crwNoticeSaved',
    });
    if (ok !== undefined) onClose();
  };
  const remove = async () => {
    const id = start.id;
    if (id === null) return;
    const ok = await run(() => deleteCrewNotice(api, id), { done: 'crwNoticeDeleted' });
    setAsking(false);
    if (ok !== undefined) onClose();
  };
  return (
    <>
      <GlassDialog
        visible={visible && !asking}
        title={t(start.id === null ? 'crwNoticeNew' : 'crwNoticeEdit')}
        confirmLabel={t('save')}
        cancelLabel={t('cancel')}
        onConfirm={() => void save()}
        onCancel={onClose}
        busy={busy}
        confirmDisabled={!v.title.trim() || !v.body.trim()}
      >
        <Txt variant="label" color={light.inkSoft}>
          {t('crwAudience')}
        </Txt>
        <FilterChips
          inset={0}
          options={(Object.keys(AUDIENCE_KEYS) as CrewAudience[]).map((k) => ({ key: k, label: t(AUDIENCE_KEYS[k]) }))}
          value={v.audience}
          onChange={(audience) => set({ audience })}
        />
        <LabeledField
          label={t('crwNoticeTitle')}
          value={v.title}
          onChangeText={(title) => set({ title })}
          maxLength={100}
        />
        <LabeledField
          label={t('crwNoticeBody')}
          value={v.body}
          onChangeText={(body) => set({ body })}
          multiline
          maxLength={4000}
        />
        <ToggleRow label={t('crwPinned')} value={v.pinned} onChange={(pinned) => set({ pinned })} />
        <ToggleRow label={t('crwActive')} value={v.active !== false} onChange={(active) => set({ active })} />
        {start.id !== null ? (
          <TextButton label={t('delete')} color={light.danger} onPress={() => setAsking(true)} />
        ) : null}
      </GlassDialog>
      <GlassDialog
        visible={visible && asking}
        title={t('crwNoticeDeleteAsk')}
        confirmLabel={t('delete')}
        cancelLabel={t('cancel')}
        onConfirm={() => void remove()}
        onCancel={() => setAsking(false)}
        busy={busy}
        danger
      />
    </>
  );
}

const s = StyleSheet.create({
  page: { flex: 1, gap: space.sm, paddingTop: space.sm },
  grow: { flex: 1 },
  split: { flex: 1, flexDirection: 'row' },
  listPane: { width: 360, borderRightWidth: StyleSheet.hairlineWidth, borderRightColor: light.line },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  notice: {
    gap: space.xs,
    paddingVertical: space.md,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
});

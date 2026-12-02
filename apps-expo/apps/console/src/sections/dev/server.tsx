// 서버 업데이트 (developer): update now, the update channel and schedule, skip the next automatic update, backup,
// restart, roll back to the previous version, the sealed key copy, and the update log. Every press is one server job
// (POST /v1/admin/host/jobs) behind a fresh password step-up, asked before the call: the developer's step-up is
// single-use and a refused job request carries no `stepup_required` to react to. Ported from the previous console
// (host_update.dart, host_controls.dart, server_recovery.dart).

import { useEffect, useRef, useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { useApi } from '@uzipsa/api';
import {
  base64Bytes,
  hostJobOutput,
  keepKeyCopy,
  passphraseHex,
  queueHostJob,
  scheduleArg,
  waitHostJob,
  type HostJob,
  type HostJobKind,
} from '@uzipsa/api/src/dev';
import { useT, type T } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, SecondaryButton, StatusPill, Txt, light, space } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { saveBlob } from '../../files';
import { Card, LabeledField, Loaded, Muted, Reveal, Screen, useRun, type RunOptions } from '../../kit';
import { isGoing, jobReason, jobState, kindLabel, UPDATE_KINDS, useHostJobs } from './jobs';

const DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'] as const;
/** As the server tool's keys-backup asks. */
const MIN_PASS = 12;
const ROLLBACK_WAIT_MS = 30 * 60_000;
const KEYS_WAIT_MS = 10 * 60_000;
const SEOUL_MS = 9 * 3_600_000;

export default function ServerScreen() {
  const jobs = useHostJobs();
  // Update, rollback and restart restart the API: a failed poll must not unmount the cards, nor a wait or the key copy.
  const list = jobs.data?.jobs ?? [];
  return (
    <Screen>
      <UpdateCard jobs={list} />
      <HostSettingsCard />
      <RecoveryCard jobs={list} />
      <Loaded query={jobs}>{(d) => <UpdateLog jobs={d.jobs} />}</Loaded>
    </Screen>
  );
}

/** One server job through the password asked first; resolves to the queued job, or undefined (cancelled or failed). */
export function useJob() {
  const api = useApi();
  const { run, busy } = useRun();
  const queue = (kind: HostJobKind, arg = '', opts: RunOptions = {}) =>
    run(() => queueHostJob(api, kind, arg), { done: 'cRbJobQueued', ...opts, stepUpFirst: true });
  return { queue, busy };
}

/** The note after a waited job: done, still going, never picked up, unknown to old server tools, or the agent's reason. */
export function endNote(
  t: T,
  job: HostJob,
  done: string,
  failed: (why: string) => string,
): { text: string; bad: boolean } {
  const why = jobReason(t, job);
  if (job.state === 'ok') return { text: done, bad: false };
  if (job.state === 'queued' || job.state === 'unknown') return { text: why ?? t('hjAgentSilent'), bad: true };
  if (isGoing(job)) return { text: t('srStillRunning'), bad: false };
  if (job.state === 'rejected' && why === null) return { text: t('srOldTools'), bad: true };
  return { text: failed(why ?? t('cRbDomainNoReason')), bad: true };
}

/** Server time as Seoul wall clock, `2030-01-10 10:00`. */
export const seoulStamp = (iso: string) => {
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? '' : new Date(ms + SEOUL_MS).toISOString().slice(0, 16).replace('T', ' ');
};

/** False once the screen is gone, so a long wait stops polling. */
export function useAlive() {
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  return () => alive.current;
}

function Note({ note }: { note: { text: string; bad: boolean } | null }) {
  return (
    <Reveal show={note !== null}>
      {note ? <Txt color={note.bad ? light.danger : light.inkSoft}>{note.text}</Txt> : null}
    </Reveal>
  );
}

// ---- 지금 업데이트 ----

function UpdateCard({ jobs }: { jobs: HostJob[] }) {
  const { t } = useT();
  const { queue, busy } = useJob();
  // A run already queued or running turns the button off: a second press cannot queue a second update.
  const updating = jobs.some((j) => j.kind === 'update' && isGoing(j));
  return (
    <Card title={t('hjTitle')}>
      <Txt color={light.inkSoft}>{t('hjBody')}</Txt>
      <View style={s.row}>
        <PrimaryButton
          compact
          label={t('hjUpdateNow')}
          onPress={() => void queue('update', '', { done: 'hjQueued' })}
          disabled={busy || updating}
        />
      </View>
    </Card>
  );
}

// ---- 서버 설정: 채널, 자동 업데이트 일정, 백업, 건너뛰기, 다시 시작 ----

function HostSettingsCard() {
  const { t } = useT();
  const { queue, busy } = useJob();
  const [channel, setChannel] = useState<'stable' | 'beta'>('stable');
  const [day, setDay] = useState<string>('mon');
  const [time, setTime] = useState('04:00');
  const [badTime, setBadTime] = useState(false);
  const [restart, setRestart] = useState(false);
  const dayNames = t('cRbDays').split(',');
  const schedule = () => {
    const arg = scheduleArg(day, time);
    setBadTime(arg === null);
    if (arg) void queue('schedule', arg);
  };
  return (
    <Card title={t('cRbHostTitle')}>
      <View style={s.block}>
        <Txt variant="label" color={light.inkSoft}>
          {t('cRbChannel')}
        </Txt>
        <FilterChips
          wrap
          inset={0}
          value={channel}
          onChange={setChannel}
          options={[
            { key: 'stable', label: t('cRbChannelStable') },
            { key: 'beta', label: t('cRbChannelBeta') },
          ]}
        />
        <View style={s.row}>
          <SecondaryButton label={t('cRbApply')} onPress={() => void queue('channel', channel)} disabled={busy} />
        </View>
      </View>
      <View style={s.block}>
        <Txt variant="label" color={light.inkSoft}>
          {t('cRbSchedule')}
        </Txt>
        <FilterChips
          wrap
          inset={0}
          value={day}
          onChange={setDay}
          options={[
            { key: 'daily', label: t('cRbDaily') },
            ...DAYS.map((d, i) => ({ key: d as string, label: dayNames[i] ?? d })),
            { key: 'off', label: t('cRbOff') },
          ]}
        />
        <Reveal show={day !== 'off'}>
          <LabeledField
            label={t('cRbTime')}
            value={time}
            onChangeText={setTime}
            hint={badTime ? t('cRbInvalidTime') : undefined}
          />
        </Reveal>
        <View style={s.row}>
          <SecondaryButton label={t('cRbApply')} onPress={schedule} disabled={busy} />
        </View>
      </View>
      <View style={s.row}>
        <SecondaryButton label={t('cRbBackupNow')} onPress={() => void queue('backup-now')} disabled={busy} />
        <SecondaryButton label={t('cRbSkipUpdate')} onPress={() => void queue('update-skip')} disabled={busy} />
        <SecondaryButton label={t('cRbRestart')} onPress={() => setRestart(true)} disabled={busy} />
      </View>
      <GlassDialog
        visible={restart}
        title={t('cRbRestart')}
        body={t('cRbRestartConfirm')}
        confirmLabel={t('cRbRestart')}
        cancelLabel={t('cancel')}
        danger
        busy={busy}
        onCancel={() => setRestart(false)}
        onConfirm={() => {
          setRestart(false);
          void queue('restart', 'all');
        }}
      />
    </Card>
  );
}

// ---- 복구: 이전 버전으로 되돌리기, 비밀 키 사본 ----

function RecoveryCard({ jobs }: { jobs: HostJob[] }) {
  const { t, error } = useT();
  const api = useApi();
  const alive = useAlive();
  const { queue, busy } = useJob();
  const { run } = useRun();
  const [asking, setAsking] = useState<'rollback' | 'kept' | null>(null);
  const [note, setNote] = useState<{ text: string; bad: boolean } | null>(null);
  const [pass, setPass] = useState('');
  const [again, setAgain] = useState('');
  const [passError, setPassError] = useState<string | null>(null);
  const [waiting, setWaiting] = useState(false);
  const [keyJob, setKeyJob] = useState<string | null>(null);

  const rollback = async () => {
    setAsking(null);
    const job = await queue('rollback', '', { done: 'srRunning' });
    if (!job) return;
    setNote({ text: t('srRunning'), bad: false });
    setWaiting(true);
    try {
      // A rollback backs up first; after 30 minutes the update log keeps the result.
      const end = await waitHostJob(api, job.id, { limitMs: ROLLBACK_WAIT_MS, alive });
      if (alive()) setNote(endNote(t, end, t('srRollbackDone'), (why) => t('srFailed', { reason: why })));
    } catch (e) {
      if (alive()) setNote({ text: error(e), bad: true });
    } finally {
      if (alive()) setWaiting(false);
    }
  };

  const keys = async () => {
    const refused =
      [...pass].length < MIN_PASS ? t('srKeysPassShort') : pass !== again ? t('srKeysPassMismatch') : null;
    setPassError(refused);
    if (refused) return;
    const job = await queue('keys-backup', passphraseHex(pass), { done: 'srKeysRunning' });
    if (!job) return;
    setPass('');
    setAgain('');
    setWaiting(true);
    try {
      const end = await waitHostJob(api, job.id, { limitMs: KEYS_WAIT_MS, alive });
      if (!alive()) return;
      if (end.state !== 'ok') return setNote(endNote(t, end, '', (why) => t('srKeysFailed', { reason: why })));
      // The sealed copy is handed out once; the read itself is a developer step-up.
      const text = await run(() => hostJobOutput(api, job.id));
      if (text === undefined) return;
      if (text === null) {
        if (alive()) setNote({ text: t('srKeysFailed', { reason: t('cRbDomainNoReason') }), bad: true });
        return;
      }
      // The server has handed the only copy out: save it even when the screen is already gone.
      saveBlob(
        new Blob([base64Bytes(text) as BlobPart]),
        `uzipsa-keys-${seoulStamp(new Date().toISOString()).replace(/\D/g, '')}.env.enc`,
      );
      if (!alive()) return;
      // A browser can report a save that never happened: only the developer's word records the copy as kept.
      setKeyJob(job.id);
      setAsking('kept');
    } catch (e) {
      if (alive()) setNote({ text: error(e), bad: true });
    } finally {
      if (alive()) setWaiting(false);
    }
  };

  const kept = async (yes: boolean) => {
    setAsking(null);
    const jobId = keyJob;
    setKeyJob(null);
    if (!jobId) return;
    if (!yes) return setNote({ text: t('srKeysNotKept'), bad: false });
    const ok = await run(() => keepKeyCopy(api, jobId), { done: 'srKeysDone' });
    if (ok !== undefined) setNote({ text: t('srKeysDone'), bad: false });
  };

  // A rollback still going (this press or an earlier one) turns the button off, as 지금 업데이트 does.
  const rollingBack = jobs.some((j) => j.kind === 'rollback' && isGoing(j));
  const off = busy || waiting;
  return (
    <Card title={t('srTitle')}>
      <Muted>{t('srRollbackBody')}</Muted>
      <View style={s.row}>
        <SecondaryButton
          label={t('srRollbackButton')}
          onPress={() => setAsking('rollback')}
          disabled={off || rollingBack}
        />
      </View>
      <View style={s.block}>
        <Txt variant="label" color={light.inkSoft}>
          {t('srKeysTitle')}
        </Txt>
        <Muted>{t('srKeysBody')}</Muted>
        <LabeledField label={t('srKeysPass')} value={pass} onChangeText={setPass} secureTextEntry />
        <LabeledField
          label={t('srKeysPassAgain')}
          value={again}
          onChangeText={setAgain}
          secureTextEntry
          hint={passError ?? undefined}
        />
        <View style={s.row}>
          <SecondaryButton label={t('srKeysButton')} onPress={() => void keys()} disabled={off} />
        </View>
      </View>
      <Note note={note} />
      <GlassDialog
        visible={asking === 'rollback'}
        title={t('srRollbackButton')}
        body={t('srRollbackConfirm')}
        confirmLabel={t('srRollbackButton')}
        cancelLabel={t('cancel')}
        danger
        onCancel={() => setAsking(null)}
        onConfirm={() => void rollback()}
      />
      <GlassDialog
        visible={asking === 'kept'}
        title={t('srKeysKept')}
        body={t('srKeysKeptConfirm')}
        confirmLabel={t('srKeysKept')}
        cancelLabel={t('cancel')}
        onCancel={() => void kept(false)}
        onConfirm={() => void kept(true)}
      />
    </Card>
  );
}

// ---- 업데이트 기록 ----

function UpdateLog({ jobs }: { jobs: HostJob[] }) {
  const { t } = useT();
  const [view, setView] = useState<'updates' | 'all'>('updates');
  const listed = (j: HostJob) => view === 'all' || UPDATE_KINDS.has(j.kind);
  const empty = !jobs.some(listed);
  return (
    <Card title={t('devUpdateLog')}>
      <Muted>{t('devUpdateLogHint')}</Muted>
      <FilterChips
        wrap
        inset={0}
        value={view}
        onChange={setView}
        options={[
          { key: 'updates', label: t('devUpdateLogUpdates') },
          { key: 'all', label: t('devUpdateLogAll') },
        ]}
      />
      <Reveal show={empty}>
        <Muted>{t('hjEmpty')}</Muted>
      </Reveal>
      {/* Every row stays mounted so the filter fades rows in and out; a new job fades in on its poll.
          shortcut: a job pushed past the newest 50 leaves without a fade, rare enough to wait for a list component */}
      {jobs.map((j) => (
        <Reveal key={j.id} show={listed(j)}>
          <LogRow t={t} job={j} />
        </Reveal>
      ))}
    </Card>
  );
}

function LogRow({ t, job }: { t: T; job: HostJob }) {
  const state = jobState(t, job.state);
  const arg = job.kind === 'channel' || job.kind === 'schedule' || job.kind === 'restart' ? job.arg : '';
  return (
    <View style={s.log}>
      <View style={s.logHead}>
        <Txt weight="700" style={s.grow}>
          {arg ? `${kindLabel(t, job.kind)} · ${arg}` : kindLabel(t, job.kind)}
        </Txt>
        <StatusPill tone={state.tone} label={state.label} />
      </View>
      <Muted>{job.step ? `${seoulStamp(job.created_at)} · ${job.step}` : seoulStamp(job.created_at)}</Muted>
    </View>
  );
}

const s = StyleSheet.create({
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm, alignItems: 'center' },
  block: { gap: space.sm },
  log: { gap: 2, paddingVertical: space.sm, borderTopWidth: 1, borderTopColor: light.line },
  logHead: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  grow: { flex: 1, minWidth: 0 },
});

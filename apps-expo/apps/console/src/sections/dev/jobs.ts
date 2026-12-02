// Server job wording and the job list query shared by the developer screens (서버 업데이트, 설정 마법사).

import { useQuery } from '@tanstack/react-query';

import { useApi } from '@uzipsa/api';
import { GOING_JOB_STATES, hostJobs, type HostJob } from '@uzipsa/api/src/dev';
import type { MessageKey, T } from '@uzipsa/i18n';

import { adminKey } from '../../kit';

/** While a job may still change, the list asks again this often; otherwise it waits for a press or a realtime event. */
export const JOB_POLL_MS = 3_000;

const KINDS: Record<string, MessageKey> = {
  update: 'hjKindUpdate',
  'status-refresh': 'cRbKindStatusRefresh',
  'backup-now': 'cRbKindBackupNow',
  'update-skip': 'cRbKindUpdateSkip',
  channel: 'cRbKindChannel',
  restart: 'cRbKindRestart',
  schedule: 'cRbKindSchedule',
  heartbeat: 'cRbKindHeartbeat',
  'domain-check': 'cRbKindDomainCheck',
  'domain-set': 'cRbKindDomainSet',
  'workhost-set': 'cRbKindWorkhostSet',
  'edge-split': 'cRbKindEdgeSplit',
  'devhost-set': 'cRbKindDevhostSet',
  rollback: 'srKindRollback',
  'keys-backup': 'srKindKeysBackup',
  'keys-confirm': 'srKindKeysConfirm',
};

const STATES: Record<string, { label: MessageKey; tone: 'consult' | 'requested' | 'paid' | 'cancelled' | 'done' }> = {
  queued: { label: 'hjStateQueued', tone: 'consult' },
  running: { label: 'hjStateRunning', tone: 'requested' },
  ok: { label: 'hjStateOk', tone: 'paid' },
  failed: { label: 'hjStateFailed', tone: 'cancelled' },
  rolled_back: { label: 'hjStateRolledBack', tone: 'cancelled' },
  rejected: { label: 'cRbStateRejected', tone: 'cancelled' },
  unknown: { label: 'hjStateUnclaimed', tone: 'cancelled' },
};

/** Kinds that belong to the update log's "updates" view. */
export const UPDATE_KINDS = new Set([
  'update',
  'update-skip',
  'channel',
  'schedule',
  'rollback',
  'restart',
  'backup-now',
]);

export const kindLabel = (t: T, kind: string) => (KINDS[kind] ? t(KINDS[kind]) : kind);
export const jobState = (t: T, state: string) => {
  const s = STATES[state] ?? { label: 'hjStateCheck' as const, tone: 'done' as const };
  return { label: t(s.label), tone: s.tone };
};

/** The agent's reason for a refused or failed job; a job it never picked up says so. */
export function jobReason(t: T, job: Pick<HostJob, 'state' | 'step'>): string | null {
  if (job.state === 'queued' || job.state === 'unknown') return t('hjAgentSilent');
  const step = job.step?.trim();
  return step ? step : null;
}

export const isGoing = (job: Pick<HostJob, 'state'>) => GOING_JOB_STATES.has(job.state);

/** The newest 50 server jobs; refreshed every few seconds while one of them is still going. */
export function useHostJobs() {
  const api = useApi();
  return useQuery({
    queryKey: adminKey('host-jobs'),
    queryFn: () => hostJobs(api),
    refetchInterval: (q) => (q.state.data?.jobs.some(isGoing) ? JOB_POLL_MS : false),
  });
}

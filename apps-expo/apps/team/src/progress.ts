import type { TeamJob } from '@uzipsa/api';
import type { MessageKey } from '@uzipsa/i18n';
import type { OfflineState, OutboxOp } from '@uzipsa/offline';

type Progress = NonNullable<TeamJob['progress']>;
const ORDER: Progress[] = ['arrived', 'started', 'done'];
const STEP_OF: Record<string, Progress> = { arrive: 'arrived', start: 'started', complete: 'done' };

/** The step a queued op moves the job to, from its path (`/v1/team/jobs/<id>/<action>`). */
export const opStep = (op: Pick<OutboxOp, 'path'>): Progress | null => STEP_OF[op.path.split('/').pop() ?? ''] ?? null;

/** What the leader sees: the server's step, or a later one still queued on the phone (shown as pending). */
export function shownProgress(job: Pick<TeamJob, 'progress'>, queued: Pick<OutboxOp, 'path'>[]) {
  let step: Progress | null = job.progress ?? null;
  let pending = false;
  for (const op of queued) {
    const s = opStep(op);
    if (s && ORDER.indexOf(s) > ORDER.indexOf(step as Progress)) {
      step = s;
      pending = true;
    }
  }
  return { step, pending };
}

/** The one button the job offers now: arrive, then start; none once started (completion with photos is M3.4). */
export function nextStep(job: Pick<TeamJob, 'status' | 'progress'>, queued: Pick<OutboxOp, 'path'>[]) {
  if (job.status !== 2) return null;
  const { step } = shownProgress(job, queued);
  if (step === null) return 'arrive' as const;
  if (step === 'arrived') return 'start' as const;
  return null;
}

export const progressKey = (step: Progress): MessageKey =>
  step === 'arrived' ? 'tmPgArrived' : step === 'started' ? 'tmPgStarted' : 'tmPgDone';

/** The banner line: offline with N waiting, N waiting to send, or nothing. */
export function bannerLine(s: OfflineState): { key: MessageKey; count: number } | null {
  const count = s.queued + s.photos;
  if (!s.online) return { key: 'tmOffline', count };
  if (count > 0) return { key: 'tmQueued', count };
  return null;
}

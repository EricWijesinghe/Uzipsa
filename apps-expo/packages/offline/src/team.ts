// Team app ops for the outbox and the sync loop. Every op gets its client op id and its time when the leader taps,
// so a replay hours later still says when it happened and lands once.
import { call, randomKey, type Api } from '@uzipsa/api';
import { addDays, seoulDate } from '@uzipsa/domain';

import type { JobCache, JobView, SyncPage } from './jobs';
import type { OutboxOp } from './outbox';
import { PHOTO_PREFIX } from './photos';

export type Step = 'arrive' | 'start';

/** Pages of one sync run at most; a phone that far behind gets the rest on the next run. */
export const MAX_SYNC_PAGES = 20;

const jobPath = (jobId: string, action: string) => `/v1/team/jobs/${encodeURIComponent(jobId)}/${action}`;

function op(jobId: string, action: string, fields: Record<string, unknown>, newId: () => string): OutboxOp {
  const opId = newId();
  return { opId, jobId, method: 'POST', path: jobPath(jobId, action), body: { client_op_id: opId, ...fields } };
}

export const stepOp = (jobId: string, step: Step, at: Date = new Date(), newId = randomKey) =>
  op(jobId, step, { at: at.toISOString() }, newId);

/** The completion, naming queued photos by id; the outbox swaps in their URLs once they are up. */
export const completeOp = (
  jobId: string,
  photos: { before: string[]; after: string[] },
  checklist: boolean[],
  at: Date = new Date(),
  newId = randomKey,
) =>
  op(
    jobId,
    'complete',
    {
      at: at.toISOString(),
      before_photos: photos.before.map((id) => PHOTO_PREFIX + id),
      after_photos: photos.after.map((id) => PHOTO_PREFIX + id),
      checklist,
    },
    newId,
  );

/** The crew memo, on the version the leader saw; a version the office moved past is refused (409). */
export const memoOp = (jobId: string, memo: string, baseVersion: number, newId = randomKey) =>
  op(jobId, 'notes', { memo, base_version: baseVersion }, newId);

/**
 * Brings the store up to date: events after the cursor with fresh job views, page by page. A first run, or a phone
 * away past the server's 24 h replay window, gets a reset: the jobs from yesterday to tomorrow replace the store.
 */
export async function syncJobs(api: Api, cache: JobCache, now: Date = new Date()): Promise<void> {
  for (let i = 0; i < MAX_SYNC_PAGES; i += 1) {
    const since = await cache.cursor();
    const page = await call<SyncPage>(api, 'GET', '/v1/team/sync', { query: { since } });
    if (page.reset) {
      const today = seoulDate(now);
      const jobs = await call<JobView[]>(api, 'GET', '/v1/team/jobs', {
        query: { from: addDays(today, -1), to: addDays(today, 1) },
      });
      await cache.replace(jobs, page.cursor);
      return;
    }
    await cache.apply(page);
    if (!page.more) return;
  }
}

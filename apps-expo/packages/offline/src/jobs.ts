// The leader's jobs kept on the phone for working without signal, and the sync cursor. Customer phones are never
// stored (the app fetches them on demand), door codes never reach a job view at all. Jobs leave the store two hours
// after they are done, once the day after the visit has ended, and on sign-out.
import { addDays, seoulDate } from '@uzipsa/domain';

import type { Sql } from './sql';

export interface JobView {
  id: string;
  visit_date: string;
  status: number;
  progress?: 'arrived' | 'started' | 'done' | null;
  version?: number;
  completed_at?: string | null;
  [key: string]: unknown;
}

/** GET /v1/team/sync. */
export interface SyncPage {
  reset: boolean;
  cursor: number;
  more: boolean;
  events: { seq: number; booking_id: string; kind: string; to: string | null; at: string }[];
  jobs: JobView[];
  removed: string[];
}

export const DONE_KEEP_MS = 2 * 60 * 60 * 1000;
const CURSOR = 'sync.cursor';
const OWNER = 'owner';

/** The view as stored: everything but the customer's phone. */
export function storable(j: JobView): JobView {
  const copy: JobView = { ...j };
  delete copy.customer_phone;
  return copy;
}

/** Whether a stored job must go now: done more than 2 h ago, or its visit day and the day after are over (KST). */
export function expired(j: JobView, now: Date): boolean {
  const done = j.status === 3 || j.progress === 'done';
  if (done && j.completed_at && now.getTime() - Date.parse(j.completed_at) >= DONE_KEEP_MS) return true;
  return j.visit_date < addDays(seoulDate(now), -1);
}

export class JobCache {
  constructor(private readonly sql: Sql) {}

  async list(): Promise<JobView[]> {
    const rows = await this.sql.all<{ body: string }>('SELECT body FROM jobs ORDER BY visit_date, id');
    return rows.map((r) => JSON.parse(r.body) as JobView);
  }

  async get(id: string): Promise<JobView | null> {
    const [r] = await this.sql.all<{ body: string }>('SELECT body FROM jobs WHERE id = ?', id);
    return r ? (JSON.parse(r.body) as JobView) : null;
  }

  async cursor(): Promise<number | null> {
    const [r] = await this.sql.all<{ value: string }>('SELECT value FROM kv WHERE key = ?', CURSOR);
    return r ? Number(r.value) : null;
  }

  private async put(j: JobView) {
    await this.sql.run(
      'INSERT INTO jobs (id, visit_date, body) VALUES (?, ?, ?) ON CONFLICT (id) DO UPDATE SET visit_date = excluded.visit_date, body = excluded.body',
      j.id,
      j.visit_date,
      JSON.stringify(storable(j)),
    );
  }

  /** The leader whose jobs these are (the session subject), or null for a store from before owners were kept. */
  async owner(): Promise<string | null> {
    const [r] = await this.sql.all<{ value: string }>('SELECT value FROM kv WHERE key = ?', OWNER);
    return r?.value ?? null;
  }

  async setOwner(subject: string): Promise<void> {
    await this.putKv(OWNER, subject);
  }

  private async setCursor(cursor: number) {
    await this.putKv(CURSOR, String(cursor));
  }

  private async putKv(key: string, value: string) {
    await this.sql.run(
      'INSERT INTO kv (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value',
      key,
      value,
    );
  }

  /** One sync page: fresh views in, jobs taken away out, cursor forward. All or nothing. */
  async apply(page: SyncPage): Promise<void> {
    await this.sql.tx(async () => {
      for (const j of page.jobs) await this.put(j);
      for (const id of page.removed) await this.sql.run('DELETE FROM jobs WHERE id = ?', id);
      await this.setCursor(page.cursor);
    });
  }

  /** After a reset: the job list replaces the store and sync continues from `cursor`. */
  async replace(jobs: JobView[], cursor: number): Promise<void> {
    await this.sql.tx(async () => {
      await this.sql.run('DELETE FROM jobs');
      for (const j of jobs) await this.put(j);
      await this.setCursor(cursor);
    });
  }

  /** Drops expired jobs; returns their ids so their photos go too. */
  async purge(now: Date = new Date()): Promise<string[]> {
    const gone = (await this.list()).filter((j) => expired(j, now)).map((j) => j.id);
    for (const id of gone) await this.sql.run('DELETE FROM jobs WHERE id = ?', id);
    return gone;
  }

  async clear(): Promise<void> {
    await this.sql.run('DELETE FROM jobs');
    await this.sql.run('DELETE FROM kv WHERE key = ?', CURSOR);
  }
}

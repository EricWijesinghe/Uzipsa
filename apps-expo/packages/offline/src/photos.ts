// Job photos taken offline: each is copied into the app's own folder at once (the camera's file may be cleaned up),
// queued, and uploaded through /v1/uploads with at most 8 in flight. A queued photo survives restarts and dropped
// connections and is retried until stored. Progress steps never wait for photos; only a completion that names them
// waits until they are up (the outbox resolves `photo:<id>` placeholders at send time).
// shortcut: resumes per file, not per byte (/v1/uploads takes one whole file of up to 10 MB); add a chunked upload
// route if crews' photos ever get large enough for a dropped connection mid-file to matter.
import { isApiError, randomKey } from '@uzipsa/api';

import { retryDelayMs, type Sql } from './sql';

export const MAX_IN_FLIGHT = 8;
export const PHOTO_PREFIX = 'photo:';

/** Where queued photos live on the phone (expo-file-system in files.ts; a fake in tests). */
export interface PhotoFiles {
  /** Copies the picked file into the app's folder and returns the copy's uri. */
  keep(sourceUri: string, id: string): Promise<string>;
  discard(uri: string): Promise<void>;
}

export interface PhotoOptions {
  now?: () => number;
  random?: () => number;
  newId?: () => string;
}

interface Row {
  id: string;
  job_id: string;
  local_uri: string;
  url: string | null;
  attempts: number;
  rejected: string | null;
}

/** An upload refusal a retry cannot fix (not an image, too large, quota): the photo must be retaken. */
const refused = (e: unknown) =>
  isApiError(e) && e.status >= 400 && e.status < 500 && e.status !== 401 && e.status !== 408 && e.status !== 429;

export class PhotoQueue {
  private pumping: Promise<number> | null = null;
  private readonly now: () => number;
  private readonly random: () => number;
  private readonly newId: () => string;

  constructor(
    private readonly sql: Sql,
    private readonly upload: (localUri: string) => Promise<string>,
    private readonly files: PhotoFiles,
    opts: PhotoOptions = {},
  ) {
    this.now = opts.now ?? Date.now;
    this.random = opts.random ?? Math.random;
    this.newId = opts.newId ?? randomKey;
  }

  /** Keeps and queues a photo; the returned id goes into a completion as `photo:<id>`. */
  async add(jobId: string, sourceUri: string): Promise<string> {
    const id = this.newId();
    const local = await this.files.keep(sourceUri, id);
    await this.sql.run(
      'INSERT INTO photos (id, job_id, local_uri, created_at) VALUES (?, ?, ?, ?)',
      id,
      jobId,
      local,
      this.now(),
    );
    return id;
  }

  /** Photos not stored yet (all jobs or one), refused ones included: the leader sees what still waits. */
  async waiting(jobId?: string): Promise<{ id: string; jobId: string; rejected: string | null }[]> {
    const rows = jobId
      ? await this.sql.all<Row>('SELECT * FROM photos WHERE url IS NULL AND job_id = ? ORDER BY created_at', jobId)
      : await this.sql.all<Row>('SELECT * FROM photos WHERE url IS NULL ORDER BY created_at');
    return rows.map((r) => ({ id: r.id, jobId: r.job_id, rejected: r.rejected }));
  }

  /** Uploads due photos, up to MAX_IN_FLIGHT at once. Resolves to how many were stored. Concurrent calls share a run. */
  pump(): Promise<number> {
    if (!this.pumping) this.pumping = this.drain().finally(() => (this.pumping = null));
    return this.pumping;
  }

  private async drain(): Promise<number> {
    const due = await this.sql.all<Row>(
      'SELECT * FROM photos WHERE url IS NULL AND rejected IS NULL AND next_at <= ? ORDER BY created_at',
      this.now(),
    );
    let stored = 0;
    let next = 0;
    const worker = async () => {
      while (next < due.length) {
        const row = due[next++] as Row;
        if (await this.one(row)) stored += 1;
      }
    };
    await Promise.all(Array.from({ length: Math.min(MAX_IN_FLIGHT, due.length) }, worker));
    return stored;
  }

  private async one(row: Row): Promise<boolean> {
    try {
      const url = await this.upload(row.local_uri);
      await this.sql.run('UPDATE photos SET url = ? WHERE id = ?', url, row.id);
      return true;
    } catch (e) {
      if (refused(e)) {
        await this.sql.run('UPDATE photos SET rejected = ? WHERE id = ?', isApiError(e) ? e.code : 'refused', row.id);
      } else {
        const attempts = row.attempts + 1;
        await this.sql.run(
          'UPDATE photos SET attempts = ?, next_at = ? WHERE id = ?',
          attempts,
          this.now() + retryDelayMs(attempts, this.random),
          row.id,
        );
      }
      return false;
    }
  }

  /**
   * The body with every `photo:<id>` in its lists replaced by the stored URL; null while any is still uploading.
   * An unknown or refused photo stays as written, so the server refuses the completion and the queue pauses on it.
   */
  async resolve(body: Record<string, unknown>): Promise<Record<string, unknown> | null> {
    const out: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(body)) {
      if (!Array.isArray(v)) {
        out[k] = v;
        continue;
      }
      const list: unknown[] = [];
      for (const item of v) {
        if (typeof item !== 'string' || !item.startsWith(PHOTO_PREFIX)) {
          list.push(item);
          continue;
        }
        const [row] = await this.sql.all<Row>('SELECT * FROM photos WHERE id = ?', item.slice(PHOTO_PREFIX.length));
        if (row?.url) list.push(row.url);
        else if (row && !row.rejected) return null;
        else list.push(item);
      }
      out[k] = list;
    }
    return out;
  }

  /** Removes a job's photos, files included (purge after the job, sign-out). */
  async purge(jobId?: string): Promise<void> {
    const rows = jobId
      ? await this.sql.all<Row>('SELECT * FROM photos WHERE job_id = ?', jobId)
      : await this.sql.all<Row>('SELECT * FROM photos');
    for (const r of rows) {
      await this.files.discard(r.local_uri).catch(() => undefined);
      await this.sql.run('DELETE FROM photos WHERE id = ?', r.id);
    }
  }
}

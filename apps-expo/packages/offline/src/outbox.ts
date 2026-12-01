// The ordered outbox: team actions taken offline wait here and replay first in, first out. Each carries its client op
// id, sent as the Idempotency-Key too, so a retry after a lost answer lands once. 2xx done; a 409 saying the office
// changed the job first means the server's state wins (dropped, the app resyncs); 404 the job is gone; 5xx, 429 and no
// answer retry with backoff; any other 4xx, other 409s included, pauses the queue until the leader retries (plan §6).
import { ApiError, type Api } from '@uzipsa/api';

import { retryDelayMs, type Sql } from './sql';

export interface OutboxOp {
  opId: string;
  jobId: string;
  method: 'POST';
  path: string;
  body: Record<string, unknown>;
}

export interface Sent {
  status: number;
  body?: unknown;
}

export type Outcome = 'ack' | 'conflict' | 'gone' | 'retry' | 'auth' | 'blocked';

/**
 * The 409 codes that mean the job moved on without the leader (the office changed it, or the step already happened).
 * Other 409s (not_checked_in, phone_required, not_visit_day, ...) refuse this op as sent: dropping them would lose a
 * queued completion with its photos and checklist.
 */
export const STATE_CONFLICTS: ReadonlySet<string> = new Set(['progress_stale', 'booking_changed', 'booking_closed']);

/** What an answer (status and error code) means for the op at the head of the queue. */
export function classify(status: number, code?: string): Outcome {
  if (status >= 200 && status < 300) return 'ack';
  if (status === 409) return code !== undefined && STATE_CONFLICTS.has(code) ? 'conflict' : 'blocked';
  if (status === 404 || status === 410) return 'gone';
  if (status === 401) return 'auth';
  if (status === 0 || status === 408 || status === 429 || status >= 500) return 'retry';
  return 'blocked';
}

/** Where a flush stopped: queue empty, waiting (backoff or photos), paused on a refusal, or signed out. */
export type FlushResult = 'idle' | 'waiting' | 'blocked' | 'auth';

export interface OutboxOptions {
  now?: () => number;
  random?: () => number;
  /** Fills in what the op needs at send time (uploaded photo URLs); null means not ready yet. */
  resolve?: (body: Record<string, unknown>) => Promise<Record<string, unknown> | null>;
  /** An op the server refused with 409: the office changed the job first, so the leader's change was not applied. */
  onConflict?: (op: OutboxOp) => void;
}

interface Row {
  seq: number;
  op_id: string;
  job_id: string;
  method: string;
  path: string;
  body: string;
  attempts: number;
  next_at: number;
  blocked: string | null;
}

const toOp = (r: Row): OutboxOp => ({
  opId: r.op_id,
  jobId: r.job_id,
  method: 'POST',
  path: r.path,
  body: JSON.parse(r.body) as Record<string, unknown>,
});

/** Sends one op through the signed-in API (auth refresh included). No answer is status 0. */
export const apiSender =
  (api: Api) =>
  async (op: OutboxOp): Promise<Sent> => {
    try {
      const res = await api.request(op.path, {
        method: op.method,
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': op.opId },
        body: JSON.stringify(op.body),
      });
      const text = await res.text();
      let body: unknown;
      try {
        body = text ? JSON.parse(text) : undefined;
      } catch {
        body = text;
      }
      return { status: res.status, body };
    } catch (e) {
      return { status: e instanceof ApiError ? e.status : 0 };
    }
  };

export class Outbox {
  private flushing: Promise<FlushResult> | null = null;
  private readonly now: () => number;
  private readonly random: () => number;

  constructor(
    private readonly sql: Sql,
    private readonly send: (op: OutboxOp) => Promise<Sent>,
    private readonly opts: OutboxOptions = {},
  ) {
    this.now = opts.now ?? Date.now;
    this.random = opts.random ?? Math.random;
  }

  /** Queues an op; the same op id twice is one op. */
  async enqueue(op: OutboxOp): Promise<void> {
    await this.sql.run(
      'INSERT OR IGNORE INTO outbox (op_id, job_id, method, path, body, created_at) VALUES (?, ?, ?, ?, ?, ?)',
      op.opId,
      op.jobId,
      op.method,
      op.path,
      JSON.stringify(op.body),
      this.now(),
    );
  }

  /** Ops still waiting (all, or one job's), oldest first: the app shows them as pending until acked. */
  async ops(jobId?: string): Promise<(OutboxOp & { blocked: string | null; attempts: number })[]> {
    const rows = jobId
      ? await this.sql.all<Row>('SELECT * FROM outbox WHERE job_id = ? ORDER BY seq', jobId)
      : await this.sql.all<Row>('SELECT * FROM outbox ORDER BY seq');
    return rows.map((r) => ({ ...toOp(r), blocked: r.blocked, attempts: r.attempts }));
  }

  async pending(): Promise<number> {
    const [r] = await this.sql.all<{ n: number }>('SELECT count(*) AS n FROM outbox');
    return r?.n ?? 0;
  }

  /** The leader retries a paused queue (after fixing what was refused, or to try once more). */
  async unblock(): Promise<void> {
    await this.sql.run('UPDATE outbox SET blocked = NULL, next_at = 0');
  }

  /** Drops a paused op the leader gave up on. */
  async discard(opId: string): Promise<void> {
    await this.sql.run('DELETE FROM outbox WHERE op_id = ?', opId);
  }

  /** Sends ops in order until the queue is empty or must wait. Concurrent calls share one run. */
  flush(): Promise<FlushResult> {
    if (!this.flushing) this.flushing = this.drain().finally(() => (this.flushing = null));
    return this.flushing;
  }

  private async drain(): Promise<FlushResult> {
    for (;;) {
      const [row] = await this.sql.all<Row>('SELECT * FROM outbox ORDER BY seq LIMIT 1');
      if (!row) return 'idle';
      if (row.blocked) return 'blocked';
      if (row.next_at > this.now()) return 'waiting';
      const op = toOp(row);
      const body = this.opts.resolve ? await this.opts.resolve(op.body) : op.body;
      if (body === null) return 'waiting';
      const sent = await this.send({ ...op, body }).catch((): Sent => ({ status: 0 }));
      const code = ApiError.from(sent.status, sent.body).code;
      const outcome = classify(sent.status, code);
      if (outcome === 'auth') return 'auth';
      if (outcome === 'retry') {
        const attempts = row.attempts + 1;
        await this.sql.run(
          'UPDATE outbox SET attempts = ?, next_at = ? WHERE seq = ?',
          attempts,
          this.now() + retryDelayMs(attempts, this.random),
          row.seq,
        );
        return 'waiting';
      }
      if (outcome === 'blocked') {
        await this.sql.run('UPDATE outbox SET blocked = ? WHERE seq = ?', code, row.seq);
        return 'blocked';
      }
      // ack, conflict (the server's state wins) or gone: the op is done either way; the next sync shows the result.
      await this.sql.run('DELETE FROM outbox WHERE seq = ?', row.seq);
      if (outcome === 'conflict') this.opts.onConflict?.(op);
    }
  }
}

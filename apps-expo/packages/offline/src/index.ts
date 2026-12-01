// @uzipsa/offline: the team app's encrypted job store, ordered outbox and photo queue, and the loop that ties them to
// the server (sync cursor, realtime, reconnects). Team app only.
import { upload, type Api, type Realtime } from '@uzipsa/api';

import { JobCache } from './jobs';
import { apiSender, Outbox, type OutboxOp, type Sent } from './outbox';
import { PhotoQueue, type PhotoFiles } from './photos';
import type { Sql } from './sql';
import { syncJobs } from './team';

export * from './jobs';
export * from './outbox';
export * from './photos';
export * from './sql';
export * from './team';

export interface TeamOfflineDeps {
  api: Api;
  sql: Sql;
  files: PhotoFiles;
  /** Overrides for tests. */
  send?: (op: OutboxOp) => Promise<Sent>;
  upload?: (localUri: string) => Promise<string>;
  sync?: () => Promise<void>;
  now?: () => Date;
}

/** What the "오프라인 – N건 대기" banner shows after a run. */
export interface OfflineState {
  queued: number;
  photos: number;
  blocked: boolean;
  online: boolean;
  /** Actions the server refused since the last run because the office changed the job first (409). */
  conflicts: number;
}

export class TeamOffline {
  readonly jobs: JobCache;
  readonly photos: PhotoQueue;
  readonly outbox: Outbox;
  private running: Promise<OfflineState> | null = null;
  private again = false;
  private conflicts = 0;
  private readonly listeners = new Set<(s: OfflineState) => void>();
  private readonly sync: () => Promise<void>;
  private readonly now: () => Date;

  constructor(deps: TeamOfflineDeps) {
    this.now = deps.now ?? (() => new Date());
    this.jobs = new JobCache(deps.sql);
    const send = deps.upload ?? ((uri: string) => upload(deps.api, { uri, name: 'photo.jpg', type: 'image/jpeg' }));
    this.photos = new PhotoQueue(deps.sql, send, deps.files);
    // Each pass syncs after the flush, so acked ops and 409s (the server won) come back as fresh job views.
    this.outbox = new Outbox(deps.sql, deps.send ?? apiSender(deps.api), {
      resolve: (body) => this.photos.resolve(body),
      onConflict: () => {
        this.conflicts += 1;
      },
    });
    this.sync = deps.sync ?? (() => syncJobs(deps.api, this.jobs, this.now()));
  }

  /** Listens to the banner state after every run. */
  subscribe(listener: (s: OfflineState) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Queues an action and tries to send it at once. */
  async act(op: OutboxOp): Promise<void> {
    await this.outbox.enqueue(op);
    void this.run();
  }

  /**
   * One pass: photos up, outbox out, sync in, expired jobs out. Never throws: no signal just leaves things queued.
   * Calls during a run fold into one more run after it.
   */
  run(): Promise<OfflineState> {
    if (this.running) {
      this.again = true;
      return this.running;
    }
    this.running = (async () => {
      let state: OfflineState;
      do {
        this.again = false;
        state = await this.pass();
      } while (this.again); // set only by calls made during a pass, so this ends
      state = { ...state, conflicts: this.conflicts };
      this.conflicts = 0;
      this.listeners.forEach((l) => l(state));
      return state;
    })().finally(() => (this.running = null));
    return this.running;
  }

  private async pass(): Promise<OfflineState> {
    await this.photos.pump();
    const flushed = await this.outbox.flush();
    let online = true;
    try {
      await this.sync();
    } catch {
      online = false;
    }
    for (const id of await this.jobs.purge(this.now())) await this.photos.purge(id);
    return {
      queued: await this.outbox.pending(),
      photos: (await this.photos.waiting()).length,
      blocked: flushed === 'blocked',
      online,
      conflicts: 0,
    };
  }

  /** Runs on every socket (re)open and every job event; the hub's resync after a gap included. */
  bind(realtime: Realtime): () => void {
    return realtime.subscribe((e) => {
      if (e.type === 'resync' || e.type.startsWith('job.')) void this.run();
    });
  }

  /**
   * Binds the store to the signed-in leader before anything reads or sends from it. A store left by another leader
   * (signed out while the app was closed, then the phone handed over) is wiped first: their customers, their queued
   * actions and photos, and their sync cursor, so the new leader's first sync is a reset.
   */
  async claim(subject: string): Promise<void> {
    if ((await this.jobs.owner()) === subject) return;
    await this.clear();
    await this.jobs.setOwner(subject);
  }

  /** Sign-out: nothing of the crew's day stays on the phone. Queued actions are dropped with it. */
  async clear(): Promise<void> {
    await this.photos.purge();
    await this.jobs.clear();
    for (const op of await this.outbox.ops()) await this.outbox.discard(op.opId);
  }
}

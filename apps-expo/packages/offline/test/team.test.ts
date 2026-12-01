import { describe, expect, it } from '@jest/globals';

import { fakeApi } from '@uzipsa/api/src/testing';

import { TeamOffline } from '../src';
import { expired, JobCache, storable, type SyncPage } from '../src/jobs';
import type { PhotoFiles } from '../src/photos';
import { completeOp, memoOp, stepOp, syncJobs } from '../src/team';
import { AT, view } from './fixtures';
import { memorySql } from './node-sql';

const page = (over: Partial<SyncPage> = {}): SyncPage => ({
  reset: false,
  cursor: 10,
  more: false,
  events: [],
  jobs: [],
  removed: [],
  ...over,
});

const noFiles: PhotoFiles = { keep: async (s) => s, discard: async () => undefined };

describe('team ops', () => {
  it('carry the client op id and the tap time; completions name queued photos', () => {
    expect(stepOp('j 1', 'arrive', AT, () => 'o1')).toEqual({
      opId: 'o1',
      jobId: 'j 1',
      method: 'POST',
      path: '/v1/team/jobs/j%201/arrive',
      body: { client_op_id: 'o1', at: '2026-12-10T00:00:00.000Z' },
    });
    expect(completeOp('j', { before: ['a'], after: ['b'] }, [true, true], AT, () => 'o2').body).toEqual({
      client_op_id: 'o2',
      at: '2026-12-10T00:00:00.000Z',
      before_photos: ['photo:a'],
      after_photos: ['photo:b'],
      checklist: [true, true],
    });
    expect(memoOp('j', '메모', 4, () => 'o3')).toMatchObject({
      path: '/v1/team/jobs/j/notes',
      body: { client_op_id: 'o3', memo: '메모', base_version: 4 },
    });
  });
});

describe('JobCache', () => {
  it('never stores the customer phone', async () => {
    const cache = new JobCache(await memorySql());
    await cache.apply(page({ jobs: [view('a')] }));
    expect((await cache.get('a'))?.customer_phone).toBeUndefined();
    expect((await cache.get('a'))?.customer_name).toBe('김지은');
    expect(storable(view('b')).customer_phone).toBeUndefined();
  });

  it('applies pages: fresh views in, jobs taken away out, cursor forward', async () => {
    const cache = new JobCache(await memorySql());
    expect(await cache.cursor()).toBeNull();
    await cache.replace([view('a'), view('b')], 5);
    await cache.apply(page({ jobs: [view('a', { progress: 'arrived' })], removed: ['b'], cursor: 9 }));
    expect((await cache.list()).map((j) => [j.id, j.progress])).toEqual([['a', 'arrived']]);
    expect(await cache.cursor()).toBe(9);
    await cache.clear();
    expect(await cache.list()).toEqual([]);
    expect(await cache.cursor()).toBeNull();
  });

  it('purges two hours after done and once the day after the visit is over (KST)', async () => {
    const now = new Date('2026-12-10T05:00:00Z'); // 14:00 KST
    expect(expired(view('a', { status: 3, completed_at: '2026-12-10T02:59:00Z' }), now)).toBe(true);
    expect(expired(view('a', { progress: 'done', completed_at: '2026-12-10T03:30:00Z' }), now)).toBe(false);
    expect(expired(view('a', { visit_date: '2026-12-09' }), now)).toBe(false);
    expect(expired(view('a', { visit_date: '2026-12-08' }), now)).toBe(true);
    const cache = new JobCache(await memorySql());
    await cache.replace([view('old', { visit_date: '2026-12-08' }), view('today')], 1);
    expect(await cache.purge(now)).toEqual(['old']);
    expect((await cache.list()).map((j) => j.id)).toEqual(['today']);
  });
});

describe('syncJobs', () => {
  it('starts with a reset (job list D-1..D+1), then replays after the cursor page by page', async () => {
    const pages: SyncPage[] = [
      page({ reset: true, cursor: 100 }),
      page({ cursor: 150, more: true, jobs: [view('a', { progress: 'arrived' })] }),
      page({ cursor: 160, removed: ['b'] }),
    ];
    const { api, calls } = fakeApi((c) => {
      if (c.path === '/v1/team/sync') return { body: pages.shift() };
      if (c.path === '/v1/team/jobs') return { body: [view('a'), view('b')] };
      return undefined;
    });
    const cache = new JobCache(await memorySql());
    const now = new Date('2026-12-10T05:00:00Z');
    await syncJobs(api, cache, now);
    expect(calls.map((c) => c.path + c.query)).toEqual([
      '/v1/team/sync',
      '/v1/team/jobs?from=2026-12-09&to=2026-12-11',
    ]);
    expect(await cache.cursor()).toBe(100);
    await syncJobs(api, cache, now);
    expect(calls.slice(2).map((c) => c.query)).toEqual(['?since=100', '?since=150']);
    expect((await cache.list()).map((j) => [j.id, j.progress])).toEqual([['a', 'arrived']]);
    expect(await cache.cursor()).toBe(160);
  });
});

describe('TeamOffline', () => {
  it('queues offline, shows what waits, and sends in order once back, then syncs', async () => {
    let online = false;
    let officeFirst = false;
    const sent: string[] = [];
    let syncs = 0;
    const { api } = fakeApi(() => undefined);
    const team = new TeamOffline({
      api,
      sql: await memorySql(),
      files: noFiles,
      send: async (op) => {
        if (!online) return { status: 0 };
        if (officeFirst) return { status: 409, body: { error: { code: 'booking_changed' } } };
        sent.push(op.opId);
        return { status: 200 };
      },
      upload: async (uri) => uri,
      sync: async () => {
        syncs += 1;
        if (!online) throw new Error('offline');
      },
      now: () => AT,
    });
    const states: unknown[] = [];
    team.subscribe((s) => states.push(s));
    await team.act(stepOp('j1', 'arrive', AT, () => 'o1'));
    await team.act(stepOp('j1', 'start', AT, () => 'o2'));
    const offline = await team.run();
    expect(offline).toEqual({ queued: 2, photos: 0, blocked: false, online: false, conflicts: 0 });
    expect(states.length).toBeGreaterThan(0);

    online = true;
    await team.outbox.unblock(); // the app's "retry now" also resets the backoff
    expect(await team.run()).toEqual({ queued: 0, photos: 0, blocked: false, online: true, conflicts: 0 });
    expect(sent).toEqual(['o1', 'o2']);
    expect(syncs).toBeGreaterThan(1);

    // The office moved the job first: the server refuses (409), the op leaves the queue and the run reports it once.
    officeFirst = true;
    await team.outbox.enqueue(memoOp('j1', 'late memo', 0, () => 'o4'));
    expect((await team.run()).conflicts).toBe(1);
    expect((await team.run()).conflicts).toBe(0);

    await team.act(stepOp('j2', 'arrive', AT, () => 'o3'));
    online = false;
    await team.clear();
    expect(await team.outbox.pending()).toBe(0);
  });

  it("is bound to one leader: another leader's jobs, queue and cursor go before the store is used", async () => {
    const { api } = fakeApi(() => undefined);
    const team = new TeamOffline({ api, sql: await memorySql(), files: noFiles, sync: async () => undefined });
    await team.claim('leader-a');
    await team.jobs.replace([view('a1')], 7);
    await team.outbox.enqueue(stepOp('a1', 'arrive', AT, () => 'oa'));

    await team.claim('leader-a'); // the same leader opening the app again keeps everything
    expect((await team.jobs.list()).map((j) => j.id)).toEqual(['a1']);
    expect(await team.outbox.pending()).toBe(1);

    // Signed out while the app was closed, then another leader signs in on this phone.
    await team.claim('leader-b');
    expect(await team.jobs.list()).toEqual([]);
    expect(await team.outbox.pending()).toBe(0);
    expect(await team.jobs.cursor()).toBeNull(); // so the first sync is a reset with leader-b's own jobs
    expect(await team.jobs.owner()).toBe('leader-b');
  });

  it('wipes a store from before owners were kept', async () => {
    const { api } = fakeApi(() => undefined);
    const team = new TeamOffline({ api, sql: await memorySql(), files: noFiles });
    await team.jobs.replace([view('old')], 3);
    await team.claim('leader-a');
    expect(await team.jobs.list()).toEqual([]);
  });

  it('runs on resync and job events from the socket', async () => {
    let syncs = 0;
    const { api } = fakeApi(() => undefined);
    const team = new TeamOffline({ api, sql: await memorySql(), files: noFiles, sync: async () => void (syncs += 1) });
    const listeners: ((e: { type: string }) => void)[] = [];
    const realtime = { subscribe: (l: (e: { type: string }) => void) => (listeners.push(l), () => undefined) };
    team.bind(realtime as never);
    listeners.forEach((l) => l({ type: 'chat.message' }));
    expect(syncs).toBe(0);
    listeners.forEach((l) => l({ type: 'job.progress' }));
    listeners.forEach((l) => l({ type: 'resync' }));
    await team.run();
    expect(syncs).toBeGreaterThanOrEqual(2);
  });
});

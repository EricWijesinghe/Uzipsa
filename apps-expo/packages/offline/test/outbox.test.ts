import { describe, expect, it } from '@jest/globals';

import { fakeApi } from '@uzipsa/api/src/testing';

import { apiSender, classify, Outbox, type OutboxOp, type Sent } from '../src/outbox';
import { retryDelayMs } from '../src/sql';
import { memoMemo, stepOf } from './fixtures';
import { memorySql } from './node-sql';

const ops = (n: number): OutboxOp[] => Array.from({ length: n }, (_, i) => stepOf(`op${i}`, `job${i}`));

describe('classify', () => {
  it('acks 2xx, lets the server win on 409, drops gone jobs, retries the transient, pauses on other 4xx', () => {
    expect([200, 201].map(classify)).toEqual(['ack', 'ack']);
    expect(classify(409)).toBe('conflict');
    expect([404, 410].map(classify)).toEqual(['gone', 'gone']);
    expect(classify(401)).toBe('auth');
    expect([0, 408, 429, 500, 503].map(classify)).toEqual(['retry', 'retry', 'retry', 'retry', 'retry']);
    expect([400, 403, 413, 422].map(classify)).toEqual(['blocked', 'blocked', 'blocked', 'blocked']);
  });

  it('backs off exponentially up to five minutes, with jitter', () => {
    expect(retryDelayMs(1, () => 0)).toBe(2000);
    expect(retryDelayMs(3, () => 0.5)).toBe(8500);
    expect(retryDelayMs(30, () => 0)).toBe(300_000);
  });
});

describe('Outbox', () => {
  it('replays first in, first out, and the same op id twice is one op', async () => {
    const sent: string[] = [];
    const box = new Outbox(await memorySql(), async (op) => {
      sent.push(op.opId);
      return { status: 200 };
    });
    for (const op of ops(3)) await box.enqueue(op);
    await box.enqueue(ops(1)[0] as OutboxOp);
    expect(await box.pending()).toBe(3);
    expect(await box.flush()).toBe('idle');
    expect(sent).toEqual(['op0', 'op1', 'op2']);
    expect(await box.pending()).toBe(0);
  });

  it('keeps order on a network failure and retries after the backoff', async () => {
    let now = 1_000;
    const answers: Sent[] = [{ status: 0 }, { status: 503 }, { status: 200 }, { status: 200 }];
    const sent: string[] = [];
    const box = new Outbox(
      await memorySql(),
      async (op) => {
        sent.push(op.opId);
        return answers.shift() as Sent;
      },
      { now: () => now, random: () => 0 },
    );
    for (const op of ops(2)) await box.enqueue(op);
    expect(await box.flush()).toBe('waiting');
    expect(await box.flush()).toBe('waiting'); // still inside the backoff: nothing sent
    expect(sent).toEqual(['op0']);
    now += 2_000;
    expect(await box.flush()).toBe('waiting'); // 503: attempt 2, 4 s
    now += 4_000;
    expect(await box.flush()).toBe('idle');
    expect(sent).toEqual(['op0', 'op0', 'op0', 'op1']);
  });

  it('drops a 409 or a gone job and carries on; pauses on a refusal until the leader retries', async () => {
    const answers: Sent[] = [
      { status: 409, body: { error: { code: 'progress_stale' } } },
      { status: 404 },
      { status: 400, body: { error: { code: 'completion_incomplete' } } },
      { status: 200 },
      { status: 200 },
    ];
    const box = new Outbox(await memorySql(), async () => answers.shift() as Sent);
    for (const op of ops(4)) await box.enqueue(op);
    expect(await box.flush()).toBe('blocked');
    const left = await box.ops();
    expect(left.map((o) => [o.opId, o.blocked])).toEqual([
      ['op2', 'completion_incomplete'],
      ['op3', null],
    ]);
    expect(await box.flush()).toBe('blocked');
    await box.unblock();
    expect(await box.flush()).toBe('idle');
  });

  it('stops on a lost session without dropping anything', async () => {
    const box = new Outbox(await memorySql(), async () => ({ status: 401 }));
    await box.enqueue(memoMemo);
    expect(await box.flush()).toBe('auth');
    expect(await box.pending()).toBe(1);
    await box.discard(memoMemo.opId);
    expect(await box.pending()).toBe(0);
  });

  it('waits while the body is not ready (photos still uploading)', async () => {
    let ready = false;
    const sent: unknown[] = [];
    const box = new Outbox(
      await memorySql(),
      async (op) => {
        sent.push(op.body);
        return { status: 200 };
      },
      { resolve: async (b) => (ready ? { ...b, before_photos: ['/v1/files/x.jpg'] } : null) },
    );
    await box.enqueue(stepOf('c1', 'j1'));
    expect(await box.flush()).toBe('waiting');
    ready = true;
    expect(await box.flush()).toBe('idle');
    expect(sent).toEqual([{ client_op_id: 'c1', at: '2026-12-10T00:00:00.000Z', before_photos: ['/v1/files/x.jpg'] }]);
  });

  it('shares one run between concurrent flushes', async () => {
    let calls = 0;
    const box = new Outbox(await memorySql(), async () => {
      calls += 1;
      return { status: 200 };
    });
    await box.enqueue(stepOf('a', 'j'));
    await Promise.all([box.flush(), box.flush()]);
    expect(calls).toBe(1);
  });

  it('sends the op id as the Idempotency-Key, and no answer as status 0', async () => {
    const { api, calls } = fakeApi((c) => (c.path.endsWith('/arrive') ? { body: { progress: 'arrived' } } : undefined));
    const op = stepOf('k1', 'j1', 'arrive');
    expect(await apiSender(api)(op)).toEqual({ status: 200, body: { progress: 'arrived' } });
    expect(calls[0]?.headers.get('Idempotency-Key')).toBe('k1');
    expect(calls[0]?.body).toEqual(op.body);
    expect((await apiSender(api)(stepOf('k2', 'j1', 'start'))).status).toBe(404);
    const dead = { ...api, request: async () => Promise.reject(new Error('offline')) };
    expect(await apiSender(dead)(op)).toEqual({ status: 0 });
  });
});

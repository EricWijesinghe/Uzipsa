import { describe, expect, it } from '@jest/globals';

import { ApiError } from '@uzipsa/api';

import { MAX_IN_FLIGHT, PhotoQueue, type PhotoFiles } from '../src/photos';
import { memorySql } from './node-sql';

function fakeFiles() {
  const kept = new Set<string>();
  const files: PhotoFiles = {
    keep: async (_source, id) => {
      kept.add(`file://app/${id}.jpg`);
      return `file://app/${id}.jpg`;
    },
    discard: async (uri) => void kept.delete(uri),
  };
  return { files, kept };
}

const ids = () => {
  let n = 0;
  return () => `p${(n += 1)}`;
};

describe('PhotoQueue', () => {
  it('keeps a copy at once and uploads it later; a completion waits until every photo is up', async () => {
    let online = false;
    let now = 0;
    const { files, kept } = fakeFiles();
    const q = new PhotoQueue(
      await memorySql(),
      async (uri) => {
        if (!online) throw new ApiError(0, 'network');
        return `https://api.test/v1/files/${uri.slice(11)}`;
      },
      files,
      { newId: ids(), now: () => now, random: () => 0 },
    );
    const a = await q.add('j1', 'file://camera/a.jpg');
    const b = await q.add('j1', 'file://camera/b.jpg');
    expect(kept.size).toBe(2);
    const body = { client_op_id: 'c', before_photos: [`photo:${a}`], after_photos: [`photo:${b}`], checklist: [true] };

    expect(await q.pump()).toBe(0);
    expect(await q.resolve(body)).toBeNull();
    expect((await q.waiting('j1')).length).toBe(2);

    online = true;
    expect(await q.pump()).toBe(0); // still inside the backoff of the failed try
    now = 10_000;
    expect(await q.pump()).toBe(2);
    expect(await q.resolve(body)).toEqual({
      client_op_id: 'c',
      before_photos: ['https://api.test/v1/files/p1.jpg'],
      after_photos: ['https://api.test/v1/files/p2.jpg'],
      checklist: [true],
    });
    expect(await q.waiting()).toEqual([]);

    await q.purge('j1');
    expect(kept.size).toBe(0);
  });

  it('marks a photo the server refuses, and leaves it in the body so the completion is refused visibly', async () => {
    const { files } = fakeFiles();
    const q = new PhotoQueue(
      await memorySql(),
      async () => {
        throw new ApiError(400, 'unsupported_image');
      },
      files,
      { newId: ids() },
    );
    const a = await q.add('j1', 'file://camera/a.heic');
    await q.pump();
    expect(await q.waiting()).toEqual([{ id: a, jobId: 'j1', rejected: 'unsupported_image' }]);
    expect(await q.resolve({ before_photos: [`photo:${a}`, 'photo:unknown'] })).toEqual({
      before_photos: [`photo:${a}`, 'photo:unknown'],
    });
    expect(await q.pump()).toBe(0); // refused photos are not retried
  });

  it('uploads at most eight at once', async () => {
    const { files } = fakeFiles();
    let live = 0;
    let peak = 0;
    const q = new PhotoQueue(
      await memorySql(),
      async (uri) => {
        live += 1;
        peak = Math.max(peak, live);
        await new Promise((r) => setTimeout(r, 5));
        live -= 1;
        return uri;
      },
      files,
      { newId: ids() },
    );
    for (let i = 0; i < 20; i += 1) await q.add('j1', `file://camera/${i}.jpg`);
    const [first, second] = await Promise.all([q.pump(), q.pump()]);
    expect(first).toBe(20);
    expect(second).toBe(20); // the same run
    expect(peak).toBe(MAX_IN_FLIGHT);
  });
});

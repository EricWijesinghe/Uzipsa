import { describe, expect, it } from '@jest/globals';

import * as crew from '../src/crew';
import type { Api } from '../src';
import { fakeApi } from '../src/testing';

// Worker pool calls (M3.3): method, path + query and body each must send. `[call, method, path, body?]`.
type Row = [(api: Api) => Promise<unknown>, string, string, unknown?];

const rows: Row[] = [
  [(a) => crew.myCrew(a, '2026-12-01', '2026-12-07'), 'GET', '/v1/team/crew?from=2026-12-01&to=2026-12-07'],
  [(a) => crew.freeWorkers(a, '2026-12-02'), 'GET', '/v1/team/crew/available?date=2026-12-02'],
  [
    (a) => crew.askForWorkers(a, '2026-12-02', { headcount: 2, note: '큰 집' }),
    'POST',
    '/v1/team/crew/requests',
    { date: '2026-12-02', headcount: 2, note: '큰 집' },
  ],
  [
    (a) => crew.askForWorkers(a, '2026-12-02', { memberId: 'w1' }),
    'POST',
    '/v1/team/crew/requests',
    { date: '2026-12-02', member_id: 'w1' },
  ],
  [(a) => crew.cancelAsk(a, 7), 'POST', '/v1/team/crew/requests/7/cancel'],
  [(a) => crew.releaseCrewDay(a, 9), 'DELETE', '/v1/team/crew/days/9'],
  [(a) => crew.myWorkDays(a, '2026-12-01', '2026-12-31'), 'GET', '/v1/team/worker/days?from=2026-12-01&to=2026-12-31'],
  [(a) => crew.answerWorkDay(a, 9, true), 'POST', '/v1/team/worker/days/9/accept', {}],
  [(a) => crew.answerWorkDay(a, 9, false, '병원'), 'POST', '/v1/team/worker/days/9/reject', { reason: '병원' }],
  [(a) => crew.setDayOff(a, '2026-12-03', true), 'PUT', '/v1/team/worker/days-off', { date: '2026-12-03', off: true }],
];

describe('worker pool calls', () => {
  // One object per row: a row without a body must not make jest pass `done` as an extra argument.
  it.each(rows.map((row, i) => ({ name: `row ${i}`, row })))('$name', async ({ row: [run, method, path, body] }) => {
    const { api, calls } = fakeApi(() => ({ body: {} }));
    await run(api);
    expect(calls).toHaveLength(1);
    const c = calls[0];
    expect(`${c?.method} ${c?.path}${c?.query}`).toBe(`${method} ${path}`);
    expect(c?.body).toEqual(body);
  });
});

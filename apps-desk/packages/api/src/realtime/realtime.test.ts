import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createApi } from '../api';
import { createMemoryTokenStore } from '../auth/token-store';
import {
  createFakeHubServer,
  deskFrame,
  FAKE_STAFF_ID,
  LIVE_CALLS,
  MY_CALLS,
} from '../testing/fake-hub';
import { createFakeServer, failure, FAKE_TICKET, json } from '../testing/fake-server';
import messages from '../testing/server-messages.json';
import responses from '../testing/server-responses.json';

import { deskMessage, OFFLINE_AFTER_MS, realtimeUrl, retryDelay } from './realtime';

import type { CallMessage } from '../schema/call-message';
import type { RealtimeFailure, RealtimeStatus } from './realtime';

async function settle(): Promise<void> {
  await vi.advanceTimersByTimeAsync(0);
}

async function setUp(): Promise<{
  readonly api: ReturnType<typeof createApi>;
  readonly server: ReturnType<typeof createFakeServer>;
  readonly hub: ReturnType<typeof createFakeHubServer>;
  readonly statuses: RealtimeStatus[];
  readonly failures: RealtimeFailure[];
  readonly received: CallMessage[];
  readonly opened: () => number;
}> {
  const server = createFakeServer();
  server.on('POST', '/v1/auth/refresh', () => json(200, responses.tokenRefresh));
  const hub = createFakeHubServer();
  const api = createApi({
    baseUrl: server.baseUrl,
    refreshTokenStore: createMemoryTokenStore('refresh-token-value'),
    fetch: server.fetch,
    createWebSocket: hub.createSocket,
  });
  await api.session.restore();
  const statuses: RealtimeStatus[] = [];
  const failures: RealtimeFailure[] = [];
  const received: CallMessage[] = [];
  let opens = 0;
  api.realtime.onStatus((status) => statuses.push(status));
  api.realtime.onFailure((reason) => failures.push(reason));
  api.realtime.onMessage((message) => received.push(message));
  api.realtime.onOpen(() => {
    opens += 1;
  });
  return { api, server, hub, statuses, failures, received, opened: () => opens };
}

describe('우집사 실시간 연결 어댑터', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it.each([
    ['http://localhost:8080', 'ws://localhost:8080/v1/ws?ticket=t1'],
    ['https://api.example.com/', 'wss://api.example.com/v1/ws?ticket=t1'],
  ])('서버 주소 %s 에서 입장권을 붙인 %s 를 만든다', (baseUrl, expected) => {
    expect(realtimeUrl(baseUrl, 't1')).toBe(expected);
  });

  it('입장권을 받아 붙고, 붙으면 따라잡으라고 알린다', async () => {
    const { api, server, hub, statuses, opened } = await setUp();

    api.realtime.start();
    await settle();

    expect(server.requests.find((r) => r.path === '/v1/realtime/ticket')?.authorization).toBe(
      'Bearer access.jwt.next',
    );
    expect(hub.connections[0]?.url).toBe(`ws://server.test/v1/ws?ticket=${FAKE_TICKET}`);
    expect(statuses).toStrictEqual(['connecting', 'online']);
    expect(opened()).toBe(1);
  });

  it('내 자리에 온 카드와 실시간 목록은 받고, 남의 자리 카드와 다른 종류는 버린다', async () => {
    const { api, hub, received } = await setUp();
    api.realtime.start();
    await settle();

    hub.send(MY_CALLS, messages.callRing);
    hub.send(LIVE_CALLS, messages.liveUpsert);
    hub.sendText(deskFrame(MY_CALLS, messages.callRing).replace(FAKE_STAFF_ID, 'someone-else'));
    hub.sendText(JSON.stringify({ type: 'chat.message', data: {} }));
    hub.sendText('not json');
    await settle();

    expect(received.map((message) => message.type)).toStrictEqual(['CALL_RING', 'LIVE_UPSERT']);
    expect(received[0]?.type === 'CALL_RING' && received[0].payload.callId).toBe(101);
  });

  it('서버가 놓친 것이 있다고 하면(resync) 다시 따라잡게 한다', async () => {
    const { api, hub, opened } = await setUp();
    api.realtime.start();
    await settle();

    hub.sendText(JSON.stringify({ type: 'resync' }));
    await settle();

    expect(opened()).toBe(2);
  });

  it('끊기면 새 입장권으로 다시 붙고, 한참 못 붙으면 연결 끊김으로 알린다', async () => {
    const { api, server, hub, statuses } = await setUp();
    api.realtime.start();
    await settle();

    hub.mode('down');
    hub.drop();
    await settle();
    expect(statuses.at(-1)).toBe('reconnecting');

    await vi.advanceTimersByTimeAsync(OFFLINE_AFTER_MS + retryDelay(6));
    expect(statuses).toContain('offline');
    expect(server.count('POST', '/v1/realtime/ticket')).toBeGreaterThan(2);

    hub.mode('open');
    api.realtime.retryNow();
    await settle();
    expect(statuses.at(-1)).toBe('online');
  });

  it('서버가 세션을 끊으면(1008) 거절로 남긴다', async () => {
    const { api, hub, failures } = await setUp();
    api.realtime.start();
    await settle();

    hub.drop(1008);
    await settle();

    expect(failures).toContainEqual({ kind: 'refused', message: 'session ended' });
  });

  it('입장권을 못 받으면 그 까닭을 남기고 다시 해 본다', async () => {
    const { api, server, failures, statuses } = await setUp();
    server.on('POST', '/v1/realtime/ticket', () => failure(503, 'UNAVAILABLE'));

    api.realtime.start();
    await settle();

    expect(failures[0]?.kind).toBe('token');
    expect(statuses.at(-1)).toBe('reconnecting');
  });

  it('로그아웃하면 멈춘다', async () => {
    const { api, hub, statuses } = await setUp();
    api.realtime.start();
    await settle();

    await api.auth.logout();
    await settle();

    expect(statuses.at(-1)).toBe('idle');
    expect(hub.openCount()).toBe(0);
  });

  it('프레임을 데스크 메시지로 바꾼다: 키는 camelCase 로, 나에게 온 카드만', () => {
    const frame = JSON.stringify({
      type: 'desk.call',
      data: JSON.parse(
        '{"type":"LIVE_REMOVE","server_time":"2026-11-10T05:05:04Z","payload":{"call_id":7}}',
      ) as unknown,
    });
    expect(deskMessage(frame, FAKE_STAFF_ID)).toMatchObject({
      type: 'LIVE_REMOVE',
      payload: { callId: 7 },
    });
    expect(deskMessage(JSON.stringify({ type: 'resync' }), null)).toBe('resync');
    expect(deskMessage(42, null)).toBeNull();
  });
});

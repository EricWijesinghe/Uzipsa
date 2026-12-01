import { describe, expect, it } from 'vitest';
import { z } from 'zod';

import { createSession } from '../auth/session';
import { createMemoryTokenStore } from '../auth/token-store';
import { createFakeServer, failure, success } from '../testing/fake-server';

import { createHttpClient } from './client';
import { createTransport } from './transport';

import type { SessionControl } from '../auth/session';
import type { FakeServer } from '../testing/fake-server';
import type { HttpClient } from './client';

const REFRESH = '/v1/auth/refresh';
const ITEMS = '/v1/items';
const itemsSchema = z.array(z.string());

interface Fixture {
  readonly server: FakeServer;
  readonly session: SessionControl;
  readonly http: HttpClient;
}

// 서버는 access-2 부터만 받아 준다. 로그인 때 받은 access-1 은 서버가 이미 버린 토큰이다.
async function setUp(): Promise<Fixture> {
  const server = createFakeServer();
  let issued = 1;
  server.on('POST', REFRESH, () => {
    issued += 1;
    return success({
      accessToken: `access-${issued}`,
      refreshToken: `refresh-${issued}`,
      role: 'staff_consultant',
      subject: 'staff-1',
    });
  });
  server.on('GET', ITEMS, (request) =>
    request.authorization === 'Bearer access-1'
      ? failure(401, 'UNAUTHORIZED_ACCESS')
      : success(['가', '나']),
  );
  const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });
  const session = createSession({ transport, store: createMemoryTokenStore() });
  await session.accept({
    accessToken: 'access-1',
    refreshToken: 'refresh-1',
    role: 'staff_consultant',
    subject: 'staff-1',
  });
  return { server, session, http: createHttpClient({ transport, session }) };
}

describe('인증이 붙는 요청', () => {
  it('서버가 토큰을 401 로 거절하면 한 번 갱신하고 같은 요청을 다시 보낸다', async () => {
    const { server, http } = await setUp();

    await expect(http.get(ITEMS, itemsSchema)).resolves.toStrictEqual(['가', '나']);

    expect(
      server.requests.map((request) => `${request.method} ${request.authorization ?? '-'}`),
    ).toStrictEqual(['GET Bearer access-1', 'POST -', 'GET Bearer access-2']);
  });

  it('여러 요청이 한꺼번에 거절돼도 갱신은 한 번이다', async () => {
    const { server, http } = await setUp();

    const results = await Promise.all(
      Array.from({ length: 5 }, async () => http.get(ITEMS, itemsSchema)),
    );

    expect(results).toHaveLength(5);
    expect(server.count('POST', REFRESH)).toBe(1);
    expect(server.count('GET', ITEMS)).toBe(10);
  });

  it('갱신한 토큰도 거절되면 더 돌지 않고 그 오류를 올린다', async () => {
    const { server, http } = await setUp();
    server.on('GET', ITEMS, () => failure(401, 'UNAUTHORIZED_ACCESS'));

    await expect(http.get(ITEMS, itemsSchema)).rejects.toMatchObject({ status: 401 });

    expect(server.count('GET', ITEMS)).toBe(2);
    expect(server.count('POST', REFRESH)).toBe(1);
  });

  it('갱신이 거절되면 세션이 끝나고 요청은 실패한다', async () => {
    const { server, session, http } = await setUp();
    server.on('POST', REFRESH, () => failure(401, 'REFRESH_TOKEN_INVALID'));

    await expect(http.get(ITEMS, itemsSchema)).rejects.toMatchObject({
      code: 'REFRESH_TOKEN_INVALID',
    });

    expect(session.isSignedIn()).toBe(false);
  });

  it('권한 없음(403)이나 다른 오류에는 갱신하지 않는다', async () => {
    const { server, http } = await setUp();
    server.on('GET', ITEMS, () => failure(403, 'FORBIDDEN_ACCESS'));

    await expect(http.get(ITEMS, itemsSchema)).rejects.toMatchObject({ code: 'FORBIDDEN_ACCESS' });

    expect(server.count('POST', REFRESH)).toBe(0);
  });

  it('로그인 전에 부르는 요청은 토큰을 싣지 않고, 401 이어도 갱신하지 않는다', async () => {
    const { server, http } = await setUp();
    server.on('POST', '/v1/auth/staff/login', () => failure(401, 'INVALID_CREDENTIALS'));

    await expect(
      http.post('/v1/auth/staff/login', itemsSchema, { body: { loginId: 'a' }, anonymous: true }),
    ).rejects.toMatchObject({ code: 'INVALID_CREDENTIALS' });

    expect(server.requests).toHaveLength(1);
    expect(server.requests[0]?.authorization).toBeNull();
  });

  it('로그인하지 않았으면 서버에 보내지 않고 막는다', async () => {
    const { server, session, http } = await setUp();
    await session.end('logout');

    await expect(http.get(ITEMS, itemsSchema)).rejects.toMatchObject({ kind: 'signed-out' });

    expect(server.requests).toHaveLength(0);
  });
});

describe('인증이 붙는 파일 받기', () => {
  const FILE = '/v1/files/report';

  it('토큰을 싣고, 401 로 거절되면 한 번 갱신해 다시 받는다', async () => {
    const { server, http } = await setUp();
    server.on('GET', FILE, (request) =>
      request.authorization === 'Bearer access-2'
        ? new Response(new Uint8Array([80, 75]), { status: 200 })
        : failure(401, 'UNAUTHORIZED_ACCESS'),
    );

    const blob = await http.download(FILE, { query: { from: '2026-11-01' } });

    expect(blob.size).toBe(2);
    expect(server.count('GET', FILE)).toBe(2);
    expect(server.count('POST', REFRESH)).toBe(1);
  });

  it('권한 없음(403)은 갱신하지 않고 그 오류를 올린다', async () => {
    const { server, http } = await setUp();
    server.on('GET', FILE, () => failure(403, 'FORBIDDEN_ACCESS'));

    await expect(http.download(FILE)).rejects.toMatchObject({ code: 'FORBIDDEN_ACCESS' });

    expect(server.count('POST', REFRESH)).toBe(0);
  });
});

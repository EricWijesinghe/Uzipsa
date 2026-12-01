import { afterEach, describe, expect, it, vi } from 'vitest';
import { z } from 'zod';

import { createFakeServer, failure, json, success } from '../testing/fake-server';
import responses from '../testing/server-responses.json';

import { ApiError } from './api-error';
import { createTransport } from './transport';

import type { RequestSpec } from './transport';

const itemSchema = z.object({ id: z.int(), name: z.string() });

function getItem(
  extra: Partial<RequestSpec<typeof itemSchema>> = {},
): RequestSpec<typeof itemSchema> {
  return { method: 'GET', path: '/v1/items/1', schema: itemSchema, ...extra };
}

async function caught(promise: Promise<unknown>): Promise<ApiError> {
  const error: unknown = await promise.then(
    () => null,
    (reason: unknown) => reason,
  );
  expect(error).toBeInstanceOf(ApiError);
  return error as ApiError;
}

describe('요청 보내기', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('봉투를 벗겨 data 만 돌려준다. 약속에 없는 칸은 버린다', async () => {
    const server = createFakeServer();
    server.on('GET', '/v1/items/1', () => success({ id: 1, name: '가', extra: true }));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    await expect(transport.request(getItem())).resolves.toStrictEqual({ id: 1, name: '가' });
  });

  it('본문은 JSON 으로, 토큰은 Bearer 로 싣는다. 본문이 없으면 Content-Type 을 붙이지 않는다', async () => {
    const server = createFakeServer();
    server.on('POST', '/v1/items', () => success({ id: 2, name: '나' }));
    server.on('GET', '/v1/items/1', () => success({ id: 1, name: '가' }));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    await transport.request(
      { method: 'POST', path: '/v1/items', schema: itemSchema, body: { name: '나' } },
      'access-1',
    );
    await transport.request(getItem({ query: { page: 0, q: '' } }));

    expect(server.requests[0]).toMatchObject({
      authorization: 'Bearer access-1',
      contentType: 'application/json',
      body: { name: '나' },
    });
    expect(server.requests[1]).toMatchObject({ authorization: null, contentType: null });
    expect(server.requests[1]?.query.toString()).toBe('page=0');
  });

  it('data 없이 온 성공 응답은 undefined 로 읽는다', async () => {
    const server = createFakeServer();
    server.on('DELETE', '/v1/items/1', () => json(200, responses.ok));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    await expect(
      transport.request({ method: 'DELETE', path: '/v1/items/1', schema: z.undefined() }),
    ).resolves.toBeUndefined();
  });

  it('우집사 오류 본문 {"error":{"code"}} 은 코드(대문자) · 상태를 실은 오류로 바꾼다', async () => {
    const transport = createTransport({
      baseUrl: 'http://server.test',
      fetch: async () =>
        Promise.resolve(
          new Response('{"error":{"code":"memo_changed","request_id":"r1"}}', { status: 409 }),
        ),
    });

    const error = await caught(transport.request(getItem()));

    expect(error).toMatchObject({ kind: 'server', status: 409, code: 'MEMO_CHANGED' });
  });

  it('선 위는 snake_case 다: 보낼 때 본문 · 쿼리의 키를 바꾸고, 받을 때 camelCase 로 되돌린다', async () => {
    const seen: { url: string; body: unknown }[] = [];
    const transport = createTransport({
      baseUrl: 'http://server.test',
      fetch: async (url, init) => {
        seen.push({ url, body: JSON.parse(typeof init.body === 'string' ? init.body : '') });
        return Promise.resolve(
          new Response('{"call_id":7,"my_phone":{"number070":"0701"}}', { status: 200 }),
        );
      },
    });

    const result = await transport.request({
      method: 'POST',
      path: '/v1/x',
      schema: z.object({ callId: z.number(), myPhone: z.object({ number070: z.string() }) }),
      query: { answeredByUserId: 'u1' },
      body: { phoneId: 11, callerNumber: '010' },
    });

    expect(seen[0]).toStrictEqual({
      url: 'http://server.test/v1/x?answered_by_user_id=u1',
      body: JSON.parse('{"phone_id":11,"caller_number":"010"}') as unknown,
    });
    expect(result).toStrictEqual({ callId: 7, myPhone: { number070: '0701' } });
  });

  it('성공인데 모양이 다르면 받은 자리에서 오류가 난다. 어긋난 자리만 적고 값은 싣지 않는다', async () => {
    const server = createFakeServer();
    server.on('GET', '/v1/items/1', () => success({ id: '비밀-값', name: null }));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    const error = await caught(transport.request(getItem()));

    expect(error.kind).toBe('invalid-response');
    expect(error.message).toContain('id: invalid_type');
    expect(error.message).toContain('name: invalid_type');
    expect(error.message).not.toContain('비밀-값');
  });

  it('봉투가 아닌 응답: 오류 상태면 http, 성공 상태면 모양 오류다', async () => {
    const server = createFakeServer();
    server.on('GET', '/v1/items/1', () => new Response('Invalid CORS request', { status: 403 }));
    server.on('GET', '/v1/items/2', () => new Response('<html></html>', { status: 200 }));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    const rejected = await caught(transport.request(getItem()));
    const broken = await caught(transport.request(getItem({ path: '/v1/items/2' })));

    expect(rejected).toMatchObject({ kind: 'http', status: 403, code: null });
    expect(broken).toMatchObject({ kind: 'invalid-response', status: 200 });
  });

  it('연결하지 못하면 network 오류다', async () => {
    const transport = createTransport({
      baseUrl: 'http://server.test',
      fetch: async () => Promise.reject(new TypeError('fetch failed')),
    });

    const error = await caught(transport.request(getItem()));

    expect(error.kind).toBe('network');
  });

  it('시간 한도를 넘기면 요청을 끊고 timeout 오류를 낸다', async () => {
    vi.useFakeTimers();
    const server = createFakeServer();
    server.on(
      'GET',
      '/v1/items/1',
      async (request) =>
        new Promise<Response>((_resolve, reject) => {
          request.signal?.addEventListener('abort', () => {
            reject(new DOMException('aborted', 'AbortError'));
          });
        }),
    );
    const transport = createTransport({
      baseUrl: server.baseUrl,
      fetch: server.fetch,
      timeoutMs: 5_000,
    });

    const pending = caught(transport.request(getItem()));
    await vi.advanceTimersByTimeAsync(5_000);

    expect((await pending).kind).toBe('timeout');
  });

  it('부른 쪽이 그만둔 요청은 ApiError 로 바꾸지 않고 그대로 올린다', async () => {
    const server = createFakeServer();
    server.on(
      'GET',
      '/v1/items/1',
      async (request) =>
        new Promise<Response>((_resolve, reject) => {
          request.signal?.addEventListener('abort', () => {
            reject(new DOMException('aborted', 'AbortError'));
          });
        }),
    );
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });
    const controller = new AbortController();

    const pending = transport.request(getItem({ signal: controller.signal }));
    controller.abort();

    await expect(pending).rejects.toMatchObject({ name: 'AbortError' });
    await expect(pending).rejects.not.toBeInstanceOf(ApiError);
  });
});

describe('파일 받기', () => {
  const FILE = '/v1/files/report';

  function file(bytes: readonly number[]): Response {
    return new Response(new Uint8Array(bytes), {
      status: 200,
      headers: { 'Content-Type': 'application/octet-stream' },
    });
  }

  it('성공이면 봉투를 찾지 않고 본문을 파일 그대로 돌려준다', async () => {
    const server = createFakeServer();
    server.on('GET', FILE, () => file([80, 75, 3, 4]));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    const blob = await transport.download(
      { path: FILE, query: { from: '2026-11-01' } },
      'access-1',
    );

    expect([...new Uint8Array(await blob.arrayBuffer())]).toStrictEqual([80, 75, 3, 4]);
    expect(server.requests[0]).toMatchObject({ method: 'GET', authorization: 'Bearer access-1' });
    expect(server.requests[0]?.query.toString()).toBe('from=2026-11-01');
  });

  it('실패는 다른 요청과 같은 봉투로 오므로 코드 · 상태를 실은 오류로 바꾼다', async () => {
    const server = createFakeServer();
    server.on('GET', FILE, () => failure(400, 'MARKETING_STATS_PERIOD_TOO_LONG'));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    const error = await caught(transport.download({ path: FILE }));

    expect(error).toMatchObject({
      kind: 'server',
      status: 400,
      code: 'MARKETING_STATS_PERIOD_TOO_LONG',
    });
  });

  it('봉투가 아닌 실패 응답은 http 오류다', async () => {
    const server = createFakeServer();
    server.on('GET', FILE, () => new Response('<html>502</html>', { status: 502 }));
    const transport = createTransport({ baseUrl: server.baseUrl, fetch: server.fetch });

    expect(await caught(transport.download({ path: FILE }))).toMatchObject({
      kind: 'http',
      status: 502,
    });
  });

  it('연결하지 못하면 network 오류다', async () => {
    const transport = createTransport({
      baseUrl: 'http://server.test',
      fetch: async () => Promise.reject(new TypeError('Failed to fetch')),
    });

    expect(await caught(transport.download({ path: FILE }))).toMatchObject({ kind: 'network' });
  });
});

import { camelKey, camelKeys, snakeKeys } from '../http/keys';

import type { FetchFunction } from '../http/transport';

export interface RecordedRequest {
  readonly method: string;
  readonly path: string;
  readonly query: URLSearchParams;
  readonly authorization: string | null;
  readonly contentType: string | null;
  readonly body: unknown;
  readonly signal: AbortSignal | null;
}

export type Responder = (request: RecordedRequest) => Response | Promise<Response>;

export interface FakeServer {
  readonly fetch: FetchFunction;
  readonly requests: RecordedRequest[];
  // 경로마다 답을 정한다. 정하지 않은 경로는 404 봉투로 답한다.
  readonly on: (method: string, path: string, responder: Responder) => void;
  readonly count: (method: string, path: string) => number;
}

const BASE_URL = 'http://server.test';

interface Envelope {
  readonly success: boolean;
  readonly data?: unknown;
  readonly errorCode?: string;
  readonly message?: string;
}

function isEnvelope(body: unknown): body is Envelope {
  return (
    typeof body === 'object' &&
    body !== null &&
    'success' in body &&
    typeof body.success === 'boolean'
  );
}

// 견본(server-responses.json)은 상담 데스크 서버의 봉투 {success, data} · camelCase 다. 우집사 서버의 모양으로 바꿔 답한다:
// 성공이면 data 를 snake_case 로(data 가 없으면 빈 본문), 실패면 {"error":{"code":"소문자"}}. 봉투가 아니면 그대로 보낸다.
function uzipsaBody(body: unknown): string {
  if (!isEnvelope(body)) {
    return JSON.stringify(body);
  }
  if (body.success) {
    return body.data === undefined ? '' : JSON.stringify(snakeKeys(body.data));
  }
  return JSON.stringify({
    error: { code: (body.errorCode ?? 'internal').toLowerCase(), message: body.message },
  });
}

export function json(status: number, body: unknown): Response {
  return new Response(uzipsaBody(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

export function success(data?: unknown): Response {
  return json(200, data === undefined ? { success: true } : { success: true, data });
}

export function failure(status: number, errorCode: string, message = '서버 문구'): Response {
  return json(status, { success: false, message, errorCode });
}

// 실시간 연결의 입장권. 가짜 서버가 늘 같은 것을 준다.
export const FAKE_TICKET = 'ticket-1';

function record(input: string, init: RequestInit): RecordedRequest {
  const url = new URL(input);
  const headers = new Headers(init.headers);
  // 테스트는 상담 데스크의 이름(camelCase)으로 본다. 선 위의 snake_case 는 transport 테스트가 따로 본다.
  const query = new URLSearchParams();
  for (const [key, value] of url.searchParams) {
    query.append(camelKey(key), value);
  }
  return {
    method: init.method ?? 'GET',
    path: url.pathname,
    query,
    authorization: headers.get('Authorization'),
    contentType: headers.get('Content-Type'),
    body: typeof init.body === 'string' ? camelKeys(JSON.parse(init.body)) : undefined,
    signal: init.signal ?? null,
  };
}

export function createFakeServer(): FakeServer & { readonly baseUrl: string } {
  const responders = new Map<string, Responder>();
  const requests: RecordedRequest[] = [];
  return {
    baseUrl: BASE_URL,
    requests,
    on: (method, path, responder) => {
      responders.set(`${method} ${path}`, responder);
    },
    count: (method, path) =>
      requests.filter((request) => request.method === method && request.path === path).length,
    fetch: async (input, init) => {
      const request = record(input, init);
      requests.push(request);
      const responder = responders.get(`${request.method} ${request.path}`);
      if (
        responder === undefined &&
        request.method === 'POST' &&
        request.path === '/v1/realtime/ticket'
      ) {
        return success({ ticket: FAKE_TICKET, expiresIn: 30 });
      }
      return responder === undefined ? failure(404, 'NOT_FOUND') : responder(request);
    },
  };
}

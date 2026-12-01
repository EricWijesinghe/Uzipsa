import { isApiError } from './api-error';

import type { SessionControl } from '../auth/session';
import type { DownloadSpec, HttpMethod, Transport } from './transport';
import type { z } from 'zod';

export interface CallOptions {
  // 화면을 떠나거나 조건이 바뀌어 필요 없어진 조회를 그만둘 때 쓴다.
  readonly signal?: AbortSignal | undefined;
}

export interface RequestOptions extends CallOptions {
  readonly query?: object | undefined;
  readonly body?: unknown;
  readonly timeoutMs?: number | undefined;
  // 로그인 전에 부르는 것(가입 · 로그인). 토큰을 싣지 않는다.
  readonly anonymous?: boolean | undefined;
}

type Send = <Schema extends z.ZodType>(
  path: string,
  schema: Schema,
  options?: RequestOptions,
) => Promise<z.output<Schema>>;

export interface DownloadOptions extends CallOptions {
  readonly query?: object | undefined;
  readonly timeoutMs?: number | undefined;
}

export interface HttpClient {
  readonly get: Send;
  readonly post: Send;
  readonly put: Send;
  readonly patch: Send;
  readonly delete: Send;
  // 파일을 받는다(GET). 응답 봉투가 없으므로 모양 검사도 없다.
  readonly download: (path: string, options?: DownloadOptions) => Promise<Blob>;
}

export interface HttpClientOptions {
  readonly transport: Transport;
  readonly session: SessionControl;
}

const UNAUTHORIZED = 401;

export function createHttpClient(options: HttpClientOptions): HttpClient {
  const { transport, session } = options;

  async function authorized<Result>(
    call: (accessToken: string) => Promise<Result>,
  ): Promise<Result> {
    const accessToken = await session.getAccessToken();
    try {
      return await call(accessToken);
    } catch (error) {
      if (!isApiError(error) || error.status !== UNAUTHORIZED) {
        throw error;
      }
      // 서버가 토큰을 거절했다(서버가 다시 떠서 서명 키가 바뀌었거나, 시계가 어긋났거나, 계정이 중지됐다).
      // 한 번만 새로 받아 다시 보낸다. 갱신도 거절되면 세션이 끝난다.
      const renewed = await session.renewAfterRejection(accessToken);
      return call(renewed);
    }
  }

  function send(method: HttpMethod): Send {
    return async (path, schema, requestOptions = {}) => {
      const { anonymous, ...rest } = requestOptions;
      const spec = { method, path, schema, ...rest };
      return anonymous === true
        ? transport.request(spec)
        : authorized(async (accessToken) => transport.request(spec, accessToken));
    };
  }

  async function download(path: string, downloadOptions: DownloadOptions = {}): Promise<Blob> {
    const spec: DownloadSpec = { path, ...downloadOptions };
    return authorized(async (accessToken) => transport.download(spec, accessToken));
  }

  return {
    get: send('GET'),
    post: send('POST'),
    put: send('PUT'),
    patch: send('PATCH'),
    delete: send('DELETE'),
    download,
  };
}

import { z } from 'zod';

import { describeIssues } from '../schema/issues';

import { ApiError } from './api-error';
import { camelKeys, snakeKeys } from './keys';
import { buildUrl } from './url';

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

export type FetchFunction = (input: string, init: RequestInit) => Promise<Response>;

export interface RequestSpec<Schema extends z.ZodType> {
  readonly method: HttpMethod;
  readonly path: string;
  // 응답 본문의 모양(키를 camelCase 로 바꾼 뒤). 받은 자리에서 검사한다.
  readonly schema: Schema;
  readonly query?: object | undefined;
  readonly body?: unknown;
  readonly signal?: AbortSignal | undefined;
  readonly timeoutMs?: number | undefined;
}

// 파일 받기. 받는 것은 늘 GET 이다.
export interface DownloadSpec {
  readonly path: string;
  readonly query?: object | undefined;
  readonly signal?: AbortSignal | undefined;
  readonly timeoutMs?: number | undefined;
}

export interface Transport {
  readonly request: <Schema extends z.ZodType>(
    spec: RequestSpec<Schema>,
    accessToken?: string,
  ) => Promise<z.output<Schema>>;
  // 성공이면 본문을 파일 그대로 돌려준다. 실패는 다른 요청과 같은 봉투로 오므로 같은 오류로 바꾼다.
  readonly download: (spec: DownloadSpec, accessToken?: string) => Promise<Blob>;
}

export interface TransportOptions {
  readonly baseUrl: string;
  readonly fetch?: FetchFunction | undefined;
  readonly timeoutMs?: number | undefined;
}

// 키폰 등록 · 델피콤 불러오기는 서버가 업체를 부르고 기다리느라 몇 초 걸린다.
const DEFAULT_TIMEOUT_MS = 15_000;

// 우집사 서버는 성공이면 본문 그대로(봉투 없음, 204 는 빈 본문), 실패면 {"error":{"code":"not_found",…}} 로 답한다.
// 코드는 화면의 문구표(errors/messages.ts)에 맞춰 대문자로 바꾼다(not_found → NOT_FOUND).
const errorBodySchema = z.object({
  error: z.object({ code: z.string(), message: z.string().optional() }),
});

interface RawResponse {
  readonly status: number;
  readonly ok: boolean;
  readonly text: string;
}

// 파일을 받을 때는 본문이 글자가 아니다. 실패했을 때만 글자(오류 봉투)로 읽는다.
interface RawDownload extends RawResponse {
  readonly blob: Blob | null;
}

const ANY_FILE = 'application/octet-stream, application/json;q=0.9, */*;q=0.8';

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

interface Outgoing {
  readonly method: HttpMethod;
  readonly path: string;
  readonly query?: object | undefined;
  readonly body?: unknown;
  readonly signal?: AbortSignal | undefined;
  readonly timeoutMs?: number | undefined;
}

function requestInit(spec: Outgoing, accessToken: string | undefined, accept: string): RequestInit {
  const headers: Record<string, string> = { Accept: accept };
  if (accessToken !== undefined) {
    headers['Authorization'] = `Bearer ${accessToken}`;
  }
  if (spec.body === undefined) {
    return { method: spec.method, headers };
  }
  headers['Content-Type'] = 'application/json';
  return { method: spec.method, headers, body: JSON.stringify(snakeKeys(spec.body)) };
}

function unwrap<Schema extends z.ZodType>(
  spec: RequestSpec<Schema>,
  raw: RawResponse,
): z.output<Schema> {
  const label = `${spec.method} ${spec.path}`;
  const parsed = raw.text === '' ? undefined : parseJson(raw.text);
  if (!raw.ok) {
    const failure = errorBodySchema.safeParse(parsed);
    if (!failure.success) {
      throw new ApiError({
        kind: 'http',
        message: `${label}: 오류 본문이 아닌 응답(${raw.status})`,
        status: raw.status,
      });
    }
    const code = failure.data.error.code.toUpperCase();
    throw new ApiError({
      kind: 'server',
      message: `${label}: ${code}(${raw.status})`,
      status: raw.status,
      code,
      serverMessage: failure.data.error.message,
    });
  }
  if (raw.text !== '' && parsed === undefined) {
    throw new ApiError({
      kind: 'invalid-response',
      message: `${label}: JSON 이 아닌 응답(${raw.status})`,
      status: raw.status,
    });
  }
  const data = spec.schema.safeParse(camelKeys(parsed));
  if (!data.success) {
    throw new ApiError({
      kind: 'invalid-response',
      message: `${label}: 응답 모양이 다르다 — ${describeIssues(data.error)}`,
      status: raw.status,
      cause: data.error,
    });
  }
  return data.data;
}

export function createTransport(options: TransportOptions): Transport {
  // fetch 를 떼어 들고 부르면 브라우저가 거절한다(Illegal invocation). 전역에서 바로 부른다.
  const fetchFunction: FetchFunction =
    options.fetch ?? (async (input, init) => globalThis.fetch(input, init));
  const defaultTimeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;

  async function exchange<Raw>(
    spec: Outgoing,
    accessToken: string | undefined,
    accept: string,
    read: (response: Response) => Promise<Raw>,
  ): Promise<Raw> {
    const label = `${spec.method} ${spec.path}`;
    const timeout = new AbortController();
    const timer = setTimeout(() => {
      timeout.abort();
    }, spec.timeoutMs ?? defaultTimeoutMs);
    const signal =
      spec.signal === undefined ? timeout.signal : AbortSignal.any([timeout.signal, spec.signal]);
    try {
      const query = spec.query === undefined ? undefined : (snakeKeys(spec.query) as object);
      const response = await fetchFunction(buildUrl(options.baseUrl, spec.path, query), {
        ...requestInit(spec, accessToken, accept),
        signal,
      });
      // 본문을 다 읽을 때까지가 한 요청이다. 머리만 오고 본문이 멎어도 시간 한도에 걸린다.
      return await read(response);
    } catch (cause) {
      // 부른 쪽이 그만둔 요청은 오류가 아니다. 그대로 올려서 부른 쪽이 취소로 알아보게 한다.
      if (spec.signal?.aborted === true) {
        throw cause;
      }
      if (timeout.signal.aborted) {
        throw new ApiError({ kind: 'timeout', message: `${label}: 시간 초과`, cause });
      }
      throw new ApiError({ kind: 'network', message: `${label}: 연결 실패`, cause });
    } finally {
      clearTimeout(timer);
    }
  }

  async function readText(response: Response): Promise<RawResponse> {
    return { status: response.status, ok: response.ok, text: await response.text() };
  }

  async function readFile(response: Response): Promise<RawDownload> {
    return response.ok
      ? { status: response.status, ok: true, text: '', blob: await response.blob() }
      : { ...(await readText(response)), blob: null };
  }

  return {
    request: async (spec, accessToken) =>
      unwrap(spec, await exchange(spec, accessToken, 'application/json', readText)),
    download: async (spec, accessToken) => {
      const raw = await exchange({ method: 'GET', ...spec }, accessToken, ANY_FILE, readFile);
      if (raw.blob !== null) {
        return raw.blob;
      }
      // 실패한 응답이라 여기서 반드시 오류가 난다. 봉투가 아니어도 http 오류로 바뀐다.
      return unwrap({ method: 'GET', path: spec.path, schema: z.never() }, raw);
    },
  };
}

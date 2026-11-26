// JSON calls for the V1 endpoints: same auth, refresh and timeout as the typed client, plus query strings,
// Idempotency-Key, cursor pages and zod checks of the answer.

import type { z } from 'zod';

import type { Api } from './client';
import { ApiError } from './errors';
import { actionId, createIdempotency, isFinalAnswer, type Idempotency } from './idempotency';
import { parseMoney } from './v1';

export type Query = Record<string, string | number | boolean | null | undefined>;

export interface CallInit<T> {
  query?: Query;
  body?: unknown;
  /** Sends an Idempotency-Key kept until a final answer. A string names the action (e.g. one per payment card). */
  idempotent?: boolean | string;
  /** Checks the answer; a mismatch is `bad_response`. */
  schema?: z.ZodType<T>;
  timeoutMs?: number;
}

const stores = new WeakMap<Api, Idempotency>();

/** One key store per API instance (per app run). */
export function idempotencyFor(api: Api): Idempotency {
  let s = stores.get(api);
  if (!s) {
    s = createIdempotency();
    stores.set(api, s);
  }
  return s;
}

export function withQuery(path: string, query?: Query): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(query ?? {})) if (v !== null && v !== undefined && v !== '') q.set(k, String(v));
  const s = q.toString();
  return s ? `${path}?${s}` : path;
}

async function exchange(api: Api, method: string, path: string, init: CallInit<unknown>, body?: BodyInit) {
  const headers: Record<string, string> = {};
  if (init.body !== undefined) headers['Content-Type'] = 'application/json';
  const store = init.idempotent ? idempotencyFor(api) : null;
  const action = typeof init.idempotent === 'string' ? init.idempotent : actionId(method, path, init.body);
  if (store) headers['Idempotency-Key'] = store.keyFor(action);
  const payload = body ?? (init.body === undefined ? undefined : JSON.stringify(init.body));
  // No answer throws ApiError(0) here and keeps the key for the retry.
  const res = await api.request(withQuery(path, init.query), { method, headers, body: payload }, init.timeoutMs);
  const text = await res.text();
  let data: unknown;
  try {
    data = text ? JSON.parse(text) : undefined;
  } catch {
    data = text;
  }
  const error = res.ok ? null : ApiError.from(res.status, data);
  if (store && isFinalAnswer(res.status, error?.code)) store.settle(action);
  if (error) throw error;
  return { res, data };
}

/** One JSON call. Returns the parsed (and, with `schema`, checked) body; throws `ApiError` on any failure. */
export async function call<T = unknown>(api: Api, method: string, path: string, init: CallInit<T> = {}): Promise<T> {
  const { res, data } = await exchange(api, method, path, init);
  return init.schema ? parseMoney(init.schema, data, res.status) : (data as T);
}

export interface Page<T> {
  items: T[];
  /** Cursor of the next page (`X-Next-Cursor`), null on the last one. */
  next: string | null;
}

/** A cursor-paged list: `?limit&cursor=`, next cursor in the `X-Next-Cursor` header, body an array. */
export async function page<T>(api: Api, path: string, query: Query = {}, schema?: z.ZodType<T>): Promise<Page<T>> {
  const { res, data } = await exchange(api, 'GET', path, { query });
  if (!Array.isArray(data)) throw new ApiError(res.status, 'bad_response');
  const items = schema ? data.map((row) => parseMoney(schema, row, res.status)) : (data as T[]);
  return { items, next: res.headers.get('X-Next-Cursor') || null };
}

/** File answers (CSV exports): the bytes, never a token in a URL. */
export async function download(api: Api, method: string, path: string, init: CallInit<never> = {}): Promise<Blob> {
  const headers: Record<string, string> = init.body !== undefined ? { 'Content-Type': 'application/json' } : {};
  const res = await api.request(withQuery(path, init.query), {
    method,
    headers,
    body: init.body === undefined ? undefined : JSON.stringify(init.body),
  });
  if (!res.ok) throw ApiError.from(res.status, await res.json().catch(() => undefined));
  return res.blob();
}

/** Upload timeout (photos over a slow phone network). */
export const UPLOAD_TIMEOUT_MS = 60_000;

/** A picked file: a web `Blob`/`File`, or a React Native `{uri, name, type}`. */
export type UploadFile = Blob | { uri: string; name: string; type: string };

/** `POST /uploads` (multipart field `file`): the signed URL of the stored file. */
export async function upload(api: Api, file: UploadFile, name = 'upload'): Promise<string> {
  const form = new FormData();
  if (file instanceof Blob) form.append('file', file, name);
  else form.append('file', file as unknown as Blob);
  const { res, data } = await exchange(api, 'POST', '/v1/uploads', { timeoutMs: UPLOAD_TIMEOUT_MS }, form);
  const url = (data as { url?: unknown } | undefined)?.url;
  if (typeof url !== 'string' || url === '') throw new ApiError(res.status, 'bad_response');
  return url;
}

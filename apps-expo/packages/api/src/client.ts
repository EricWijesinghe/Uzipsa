import createClient from 'openapi-fetch';

import { ApiError } from './errors';
import type { paths } from './gen/openapi';
import type { Session, TokenSet } from './session';

export const TIMEOUT_MS = 20_000;

/** `/auth/*` answers are final: a 401 there means wrong credentials, except on these bearer-token paths. */
const REFRESHABLE_AUTH = ['/v1/auth/sessions', '/v1/auth/logout-all'];

/**
 * Bearer call whose 401 means "wrong password": never retried (a retry would count twice toward the lockout), so the
 * access token is refreshed before it is sent instead.
 */
const STEP_UP_PATH = '/v1/auth/staff/step-up';

/** Seconds of slack before a JWT's `exp` counts as expired. */
const EXPIRY_SLACK_S = 30;

/** True when the token's `exp` has passed (or nearly). A token that cannot be read is left to the server. */
export function tokenExpired(token: string, nowMs = Date.now()): boolean {
  try {
    const part = token.split('.')[1];
    if (!part) return false;
    const { exp } = JSON.parse(atob(part.replace(/-/g, '+').replace(/_/g, '/'))) as { exp?: unknown };
    return typeof exp === 'number' && exp - EXPIRY_SLACK_S <= nowMs / 1000;
  } catch {
    return false;
  }
}

/** Proof of a fresh password entry for sensitive staff calls (header `X-Step-Up`). Memory only, never stored. */
interface StepUp {
  token: string;
  subject: string | null;
  until: number;
}

const refreshable = (path: string) => !path.startsWith('/v1/auth/') || REFRESHABLE_AUTH.includes(path);

export interface ApiOptions {
  /** API origin, e.g. `https://uzipsa.co.kr`; paths carry the `/v1` prefix. */
  baseUrl: string;
  session: Session;
  fetch?: typeof globalThis.fetch;
  timeoutMs?: number;
}

export type Api = ReturnType<typeof createApi>;

/**
 * Typed client for the HTTP API. Adds the bearer token, a timeout, and on a 401 runs one shared token refresh,
 * then sends the request once more. A refresh refused with 400/401/403 signs out; a network failure keeps the session.
 */
export function createApi({ baseUrl, session, fetch = globalThis.fetch, timeoutMs = TIMEOUT_MS }: ApiOptions) {
  let refreshing: Promise<boolean> | null = null;
  let stepUp: StepUp | null = null;

  /** The step-up token while it is valid and belongs to the signed-in account. */
  const liveStepUp = () =>
    stepUp && stepUp.until > Date.now() && stepUp.subject === session.snapshot().subject ? stepUp.token : null;

  async function send(request: Request): Promise<Response> {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    const headers = new Headers(request.headers);
    const token = session.accessToken;
    if (token) headers.set('Authorization', `Bearer ${token}`);
    const proof = liveStepUp();
    if (proof) headers.set('X-Step-Up', proof);
    try {
      return await fetch(new Request(request, { headers, signal: controller.signal }));
    } catch {
      throw new ApiError(0, controller.signal.aborted ? 'timeout' : 'network');
    } finally {
      clearTimeout(timer);
    }
  }

  async function doRefresh(): Promise<boolean> {
    await session.restore(); // another tab or an earlier run may have rotated the token
    const refreshToken = session.refreshToken;
    if (!refreshToken) return false;
    const res = await send(
      new Request(`${baseUrl}/v1/auth/refresh`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refresh_token: refreshToken }),
      }),
    );
    if (res.ok) {
      await session.save((await res.json()) as TokenSet);
      return true;
    }
    if (res.status === 400 || res.status === 401 || res.status === 403) await session.clear();
    return false;
  }

  /** One refresh at a time: requests that fail together wait for the same answer. */
  function refreshOnce(): Promise<boolean> {
    refreshing ??= doRefresh().finally(() => {
      refreshing = null;
    });
    return refreshing;
  }

  async function authFetch(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    // The body can be read once: keep a copy for the retry.
    const retry = request.clone();
    const access = session.accessToken;
    const stale = !access || tokenExpired(access);
    if (stale && session.refreshToken && (refreshable(path) || path === STEP_UP_PATH)) await refreshOnce();
    const res = await send(request);
    if (res.status !== 401 || !refreshable(path) || !session.refreshToken) return res;
    return (await refreshOnce()) ? send(retry) : res;
  }

  const client = createClient<paths>({ baseUrl, fetch: authFetch });

  return {
    client,
    session,
    baseUrl,
    refresh: refreshOnce,
    /** For calls the OpenAPI document does not list yet (spec gap, plan §4.1): same auth, refresh and timeout. */
    request: (path: string, init?: RequestInit) => authFetch(new Request(`${baseUrl}${path}`, init)),
    /** Keeps a step-up token for `validMinutes` (server: 5), for the current account only. */
    setStepUp: (token: string, validMinutes: number) => {
      stepUp = { token, subject: session.snapshot().subject, until: Date.now() + validMinutes * 60_000 };
    },
    clearStepUp: () => {
      stepUp = null;
    },
  };
}

/** Unwraps an openapi-fetch result: the body on success, an `ApiError` otherwise. */
export async function unwrap<T>(call: Promise<{ data?: unknown; error?: unknown; response: Response }>): Promise<T> {
  const { data, error, response } = await call;
  if (!response.ok) throw ApiError.from(response.status, error);
  return data as T;
}

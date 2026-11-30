import createClient from 'openapi-fetch';

import { ApiError } from './errors';
import type { paths } from './gen/openapi';
import { COOKIE_REFRESH, parseTokens, type Session } from './session';

export const TIMEOUT_MS = 20_000;

/** `/auth/*` answers are final: a 401 there means wrong credentials, except on these bearer-token paths. */
const REFRESHABLE_AUTH = ['/v1/auth/sessions', '/v1/auth/logout-all', '/v1/auth/staff/step-up/passkey-options'];

/** Asks the server to keep the refresh token in its `__Host-` HttpOnly cookie instead of the answer body. */
export const TRANSPORT_HEADER = 'X-Refresh-Transport';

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

const REFRESH_PATH = '/v1/auth/refresh';

const refreshable = (path: string) => !path.startsWith('/v1/auth/') || REFRESHABLE_AUTH.includes(path);

/** Runs `fn` while holding the lock `name`, across every tab of this origin where the browser allows it. */
export type LockFn = <T>(name: string, fn: () => Promise<T>) => Promise<T>;

const held = new Map<string, Promise<unknown>>();

/** In-process lock: one JS instance (a phone app, a test, a browser without Web Locks). */
export const localLock: LockFn = (name, fn) => {
  const run = (held.get(name) ?? Promise.resolve()).then(fn, fn);
  held.set(
    name,
    run.catch(() => undefined),
  );
  return run;
};

interface LockManagerLike {
  request<T>(name: string, fn: () => Promise<T>): Promise<T>;
}

/**
 * Web Locks where present (every current browser), so two tabs never send the same refresh token: the server revokes
 * the whole token family on reuse. shortcut: a browser without Web Locks only narrows the race through the storage
 * re-read and the `storage` event; upgrade with a BroadcastChannel election if such browsers matter.
 */
function defaultLock(): LockFn {
  const locks = (globalThis.navigator as { locks?: LockManagerLike } | undefined)?.locks;
  return locks ? (name, fn) => locks.request(name, fn) : localLock;
}

/** Statuses whose answer must have no body. */
const NULL_BODY = new Set([204, 205, 304]);

export interface ApiOptions {
  /** API origin, e.g. `https://uzipsa.co.kr`; paths carry the `/v1` prefix. */
  baseUrl: string;
  session: Session;
  fetch?: typeof globalThis.fetch;
  timeoutMs?: number;
  /** Lock around refresh and sign-out; default: Web Locks on the web, an in-process lock elsewhere. */
  lock?: LockFn;
  /** Called with the `X-Brand-Version` response header, so the app refetches GET /brand when it moves. */
  onBrandVersion?: (version: string) => void;
  /**
   * The web console on the API's own origin: the refresh token lives in a SameSite=Strict HttpOnly cookie the page
   * cannot read. Native apps keep the body token in secure storage.
   */
  refreshCookie?: boolean;
}

export type Api = ReturnType<typeof createApi>;

/**
 * Typed client for the HTTP API. Adds the bearer token, a timeout, and on a 401 runs one shared token refresh,
 * then sends the request once more. A refresh refused with 400/401/403 signs out; a network failure keeps the session.
 */
export function createApi({
  baseUrl,
  session,
  fetch = globalThis.fetch,
  timeoutMs = TIMEOUT_MS,
  lock = defaultLock(),
  onBrandVersion,
  refreshCookie = false,
}: ApiOptions) {
  let refreshing: Promise<boolean> | null = null;
  let stepUp: StepUp | null = null;

  /** The step-up token while it is valid and belongs to the signed-in account. */
  const liveStepUp = () =>
    stepUp && stepUp.until > Date.now() && stepUp.subject === session.snapshot().subject ? stepUp.token : null;

  /** Refresh and sign-out never overlap, in this tab or another: each reads the stored token inside the lock. */
  const exclusive = <T>(fn: () => Promise<T>) => lock(`${session.namespace}.refresh`, fn);

  /**
   * One HTTP exchange. The refresh call carries neither the (expired) bearer nor the step-up token; the step-up token
   * goes to API routes only, never to /v1/auth/*. The timeout covers the whole body, not only the headers.
   */
  async function send(request: Request, ms = timeoutMs): Promise<Response> {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), ms);
    const headers = new Headers(request.headers);
    const path = new URL(request.url).pathname;
    const token = session.accessToken;
    if (token && path !== REFRESH_PATH) headers.set('Authorization', `Bearer ${token}`);
    const proof = path.startsWith('/v1/auth/') ? null : liveStepUp();
    if (proof) headers.set('X-Step-Up', proof);
    try {
      const res = await fetch(new Request(request, { headers, signal: controller.signal }));
      const body = NULL_BODY.has(res.status) ? null : await res.blob();
      const brand = res.headers.get('X-Brand-Version');
      if (brand) onBrandVersion?.(brand);
      return new Response(body, { status: res.status, statusText: res.statusText, headers: res.headers });
    } catch {
      throw new ApiError(0, controller.signal.aborted ? 'timeout' : 'network');
    } finally {
      clearTimeout(timer);
    }
  }

  /** Headers of a call that answers tokens: the cookie transport on the web console. */
  const tokenHeaders = (): Record<string, string> => (refreshCookie ? { [TRANSPORT_HEADER]: 'cookie' } : {});

  async function doRefresh(): Promise<boolean> {
    return exclusive(async () => {
      // Inside the lock: another tab may have rotated the token while this one waited, so use what is stored now.
      await session.restore();
      const refreshToken = session.refreshToken;
      if (!refreshToken) return false;
      const generation = session.generation;
      // A body token still stored from before the cookie moves into the cookie on this refresh.
      const cookie = refreshToken === COOKIE_REFRESH;
      const res = await send(
        new Request(`${baseUrl}${REFRESH_PATH}`, {
          method: 'POST',
          headers: cookie
            ? { [TRANSPORT_HEADER]: 'cookie' }
            : { 'Content-Type': 'application/json', ...tokenHeaders() },
          body: cookie ? undefined : JSON.stringify({ refresh_token: refreshToken }),
          credentials: 'same-origin',
        }),
      );
      if (res.ok) {
        const body: unknown = await res.json().catch(() => undefined);
        return session.save(parseTokens(body, res.status, cookie || refreshCookie), generation);
      }
      if ((res.status === 400 || res.status === 401 || res.status === 403) && session.generation === generation) {
        await session.clear();
      }
      return false;
    });
  }

  /** One refresh at a time: requests that fail together wait for the same answer. */
  function refreshOnce(): Promise<boolean> {
    refreshing ??= doRefresh().finally(() => {
      refreshing = null;
    });
    return refreshing;
  }

  async function authFetch(request: Request, ms?: number): Promise<Response> {
    const path = new URL(request.url).pathname;
    // The body can be read once: keep a copy for the retry.
    const retry = request.clone();
    const access = session.accessToken;
    const stale = !access || tokenExpired(access);
    if (stale && session.refreshToken && (refreshable(path) || path === STEP_UP_PATH)) await refreshOnce();
    const res = await send(request, ms);
    if (res.status !== 401 || !refreshable(path) || !session.refreshToken) return res;
    return (await refreshOnce()) ? send(retry, ms) : res;
  }

  const client = createClient<paths>({ baseUrl, fetch: (request) => authFetch(request) });

  return {
    client,
    session,
    baseUrl,
    refresh: refreshOnce,
    /** For calls the OpenAPI document does not list yet (spec gap, plan §4.1): same auth, refresh and timeout. */
    request: (path: string, init?: RequestInit, timeoutMs?: number) =>
      authFetch(new Request(`${baseUrl}${path}`, init), timeoutMs),
    /** Runs `fn` under the refresh lock (sign-out uses it so it never races a refresh in this or another tab). */
    exclusive,
    refreshCookie,
    tokenHeaders,
    /** A sign-in answer checked for storing (a cookie answer carries no refresh token). */
    parseTokens: (body: unknown, status: number) => parseTokens(body, status, refreshCookie),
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

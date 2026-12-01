import { z } from 'zod';

import { ApiError } from './errors';

/** Where the refresh token lives: secure storage on phones, browser storage on the web. */
export interface KeyStore {
  get(key: string): Promise<string | null>;
  set(key: string, value: string): Promise<void>;
  remove(key: string): Promise<void>;
  /** Web only: calls back when another tab changes a key (the window `storage` event). */
  watch?(onChange: (key: string | null) => void): void;
}

const tokenSet = z.object({
  access_token: z.string().min(1),
  refresh_token: z.string().min(1),
  role: z.string().min(1),
  subject: z.string().min(1),
  is_new: z.boolean().optional(),
});

/** Answer of /auth/verify, /auth/refresh and the staff sign-in. */
export type TokenSet = z.infer<typeof tokenSet>;

/**
 * Stored in place of the refresh token when the server keeps it in an HttpOnly cookie (the web console, M1.2): it
 * still means "signed in", and a refresh or sign-out then sends no token, only the cookie.
 */
export const COOKIE_REFRESH = 'cookie';

const cookieTokenSet = tokenSet.extend({ refresh_token: z.string().min(1).optional() });

/**
 * Checks a sign-in or refresh answer before anything is stored. Anything else, for example a challenge from a server
 * that still has an extra sign-in step, is `bad_response`, never a half sign-in. With `cookie`, an answer without
 * a refresh token (it went into the cookie) stores the cookie marker.
 */
export function parseTokens(body: unknown, status: number, cookie = false): TokenSet {
  const r = (cookie ? cookieTokenSet : tokenSet).safeParse(body);
  if (!r.success) throw new ApiError(status, 'bad_response');
  return { ...r.data, refresh_token: r.data.refresh_token ?? COOKIE_REFRESH };
}

export interface SessionState {
  signedIn: boolean;
  role: string | null;
  subject: string | null;
}

const SIGNED_OUT: SessionState = { signedIn: false, role: null, subject: null };

/**
 * Tokens for one app. The refresh token, role and subject are stored under `<namespace>.`; the access token is
 * kept in memory only. `signedIn` means a refresh token exists.
 */
export class Session {
  private access: string | null = null;
  private refresh: string | null = null;
  private state: SessionState = SIGNED_OUT;
  private gen = 0;
  private readonly listeners = new Set<() => void>();

  constructor(
    private readonly store: KeyStore,
    readonly namespace: 'customer' | 'console' | 'team',
  ) {
    // Another tab signed in, out or rotated the token: follow it.
    store.watch?.((key) => {
      if (key === this.key('refresh') || key === null) void this.restore();
    });
  }

  private key(name: string) {
    return `${this.namespace}.${name}`;
  }

  get accessToken() {
    return this.access;
  }

  get refreshToken() {
    return this.refresh;
  }

  /** Moves on every sign-out, so a refresh that started before it cannot sign the user back in. */
  get generation() {
    return this.gen;
  }

  /** Same object until something changes, as `useSyncExternalStore` needs. */
  snapshot = (): SessionState => this.state;

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  /** Reads what an earlier run (or another tab) stored. */
  async restore(): Promise<void> {
    const [refresh, role, subject] = await Promise.all([
      this.store.get(this.key('refresh')),
      this.store.get(this.key('role')),
      this.store.get(this.key('subject')),
    ]);
    // A rotation by another tab keeps this tab's access token; a sign-out or another account drops it.
    if (!refresh) {
      if (this.refresh) this.gen += 1;
      this.access = null;
    } else if (subject !== this.state.subject || role !== this.state.role) this.access = null;
    this.refresh = refresh;
    this.publish(refresh ? { signedIn: true, role, subject } : SIGNED_OUT);
  }

  /**
   * Stores new tokens. With `generation` (a refresh), the save is dropped when a sign-out happened since the refresh
   * started; returns whether it was kept. The refresh token is written last, so a reader that sees it also sees its
   * role and subject.
   */
  async save(tokens: TokenSet, generation?: number): Promise<boolean> {
    if (generation !== undefined && generation !== this.gen) return false;
    this.access = tokens.access_token;
    this.refresh = tokens.refresh_token;
    await this.store.set(this.key('role'), tokens.role);
    await this.store.set(this.key('subject'), tokens.subject);
    await this.store.set(this.key('refresh'), tokens.refresh_token);
    this.publish({ signedIn: true, role: tokens.role, subject: tokens.subject });
    return true;
  }

  /** Signs out locally. The refresh token goes first, so a reader never sees it with a missing role. */
  async clear(): Promise<void> {
    this.gen += 1;
    this.access = null;
    this.refresh = null;
    for (const k of ['refresh', 'role', 'subject']) await this.store.remove(this.key(k));
    this.publish(SIGNED_OUT);
  }

  private publish(next: SessionState) {
    const s = this.state;
    if (s.signedIn === next.signedIn && s.role === next.role && s.subject === next.subject) return;
    this.state = next;
    this.listeners.forEach((l) => l());
  }
}

/** In-memory store for tests and previews. */
export function memoryKeyStore(seed: Record<string, string> = {}): KeyStore & { data: Map<string, string> } {
  const data = new Map(Object.entries(seed));
  return {
    data,
    get: async (k) => data.get(k) ?? null,
    set: async (k, v) => void data.set(k, v),
    remove: async (k) => void data.delete(k),
  };
}

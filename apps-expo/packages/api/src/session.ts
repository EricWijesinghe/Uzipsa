/** Where the refresh token lives: secure storage on phones, browser storage on the web. */
export interface KeyStore {
  get(key: string): Promise<string | null>;
  set(key: string, value: string): Promise<void>;
  remove(key: string): Promise<void>;
}

/** Answer of /auth/verify, /auth/refresh and the staff sign-in steps. */
export interface TokenSet {
  access_token: string;
  refresh_token: string;
  role: string;
  subject: string;
  is_new?: boolean;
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
  private readonly listeners = new Set<() => void>();

  constructor(
    private readonly store: KeyStore,
    private readonly namespace: 'customer' | 'console',
  ) {}

  private key(name: string) {
    return `${this.namespace}.${name}`;
  }

  get accessToken() {
    return this.access;
  }

  get refreshToken() {
    return this.refresh;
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
    if (refresh !== this.refresh) this.access = null;
    this.refresh = refresh;
    this.publish(refresh ? { signedIn: true, role, subject } : SIGNED_OUT);
  }

  async save(tokens: TokenSet): Promise<void> {
    this.access = tokens.access_token;
    this.refresh = tokens.refresh_token;
    await Promise.all([
      this.store.set(this.key('refresh'), tokens.refresh_token),
      this.store.set(this.key('role'), tokens.role),
      this.store.set(this.key('subject'), tokens.subject),
    ]);
    this.publish({ signedIn: true, role: tokens.role, subject: tokens.subject });
  }

  async clear(): Promise<void> {
    this.access = null;
    this.refresh = null;
    await Promise.all(['refresh', 'role', 'subject'].map((k) => this.store.remove(this.key(k))));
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

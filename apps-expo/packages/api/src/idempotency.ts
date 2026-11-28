// Idempotency-Key per user action: the same key on every retry of one action, so a retry after a timeout replays the
// server's first answer (24 h) instead of charging, booking or cancelling twice (expo-port 01 §11, 02 §2.5).

/** 32 hex characters. shortcut: Math.random when the runtime has no WebCrypto (Hermes); a key needs uniqueness, not secrecy. */
export function randomKey(): string {
  const uuid = (globalThis.crypto as { randomUUID?: () => string } | undefined)?.randomUUID?.();
  if (uuid) return uuid.replace(/-/g, '');
  let s = '';
  for (let i = 0; i < 32; i += 1) s += Math.floor(Math.random() * 16).toString(16);
  return s;
}

/**
 * True when an answer is final, so the next attempt is a new action with a new key. No answer (status 0), a server
 * error (5xx) and `idempotency_in_progress` keep the key.
 */
export const isFinalAnswer = (status: number, code?: string) =>
  status > 0 && status < 500 && code !== 'idempotency_in_progress';

export interface Idempotency {
  /** The key of `action`; the same one until `settle(action)`. */
  keyFor(action: string): string;
  settle(action: string): void;
}

export function createIdempotency(newKey: () => string = randomKey): Idempotency {
  const keys = new Map<string, string>();
  return {
    keyFor(action) {
      let k = keys.get(action);
      if (!k) {
        k = newKey();
        keys.set(action, k);
      }
      return k;
    },
    settle: (action) => void keys.delete(action),
  };
}

/** The action id of a request: method, path and body, so the same click retried maps to the same key. */
export const actionId = (method: string, path: string, body: unknown) =>
  `${method} ${path} ${JSON.stringify(body ?? null)}`;

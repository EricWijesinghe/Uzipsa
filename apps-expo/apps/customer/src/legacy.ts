import { secureKeyStore, type KeyStore } from '@uzipsa/api';

import { LegacySession, type LegacySessionNative } from '../modules/legacy-session/src';
import { PENDING_KEY } from './pending';

const SESSION_KEYS = ['customer.refresh', 'customer.role', 'customer.subject'] as const;
/** The 1.6.x app's in-flight payment: `{checkout, payment, user}`. */
const LEGACY_PENDING = 'pay.pending';
export const MIGRATED_FLAG = 'legacy.migrated';

export type MigrationResult = 'done' | 'already' | 'retry';

/**
 * Carries the 1.6.x app's sign-in (and an unconfirmed payment) into this app once, before `Session.restore()`, so an
 * update is not a sign-out (update-path doc §3.5, B3). The flag is set only after a clean read; a locked keychain or a
 * module error leaves it unset, and the caller tries again on the next foreground. A sign-in this app already holds
 * is never overwritten. The old copy is removed, so a reinstalled 1.6.x build cannot replay a rotated token.
 */
export async function migrateLegacySession(
  legacy: LegacySessionNative | null = LegacySession,
  store: KeyStore = secureKeyStore,
): Promise<MigrationResult> {
  if (!legacy || (await store.get(MIGRATED_FLAG))) return 'already';
  let old: Record<string, string>;
  try {
    old = await legacy.read([...SESSION_KEYS, LEGACY_PENDING]);
  } catch {
    return 'retry';
  }
  const [refresh, role, subject] = SESSION_KEYS.map((k) => old[k]);
  if (refresh && role && subject && !(await store.get('customer.refresh'))) {
    // Refresh token last, as Session.save writes it: a reader that sees it also sees its role and subject.
    await store.set('customer.role', role);
    await store.set('customer.subject', subject);
    await store.set('customer.refresh', refresh);
  }
  const pending = legacyPending(old[LEGACY_PENDING]);
  if (pending && !(await store.get(PENDING_KEY))) await store.set(PENDING_KEY, JSON.stringify(pending));
  await legacy.remove([...SESSION_KEYS, LEGACY_PENDING]);
  await store.set(MIGRATED_FLAG, '1');
  return 'done';
}

/** The old pending payment in this app's shape; the old app did not keep the booking, so none is blocked. */
function legacyPending(raw: string | undefined) {
  if (!raw) return null;
  try {
    const p = JSON.parse(raw) as Record<string, unknown>;
    const { checkout, payment, user } = p;
    if (typeof checkout !== 'string' || typeof payment !== 'string' || typeof user !== 'string') return null;
    return { checkout, payment, booking: '', subject: user };
  } catch {
    return null; // unreadable: nothing to resume
  }
}

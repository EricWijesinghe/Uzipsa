import { secureKeyStore, type KeyStore } from '@uzipsa/api';

/**
 * A payment Toss took but the server has not confirmed yet. Kept on the device so the app keeps asking after a
 * restart, for the same account only, and never offers 결제하기 for that booking again meanwhile.
 */
export interface PendingPay {
  checkout: string;
  payment: string;
  booking: string;
  subject: string;
}

export const PENDING_KEY = 'customer.pay.pending';
let store: KeyStore = secureKeyStore;
let cached: PendingPay | null = null;

/** Tests put a memory store here. */
export function setPendingStore(next: KeyStore) {
  store = next;
  cached = null;
}

export async function savePending(p: PendingPay): Promise<void> {
  cached = p;
  await store.set(PENDING_KEY, JSON.stringify(p));
}

export async function clearPending(): Promise<void> {
  cached = null;
  await store.remove(PENDING_KEY);
}

/** The pending payment of `subject`; another account's entry is dropped, never resumed. */
export async function loadPending(subject: string | null): Promise<PendingPay | null> {
  let p: PendingPay | null = null;
  try {
    const raw = await store.get(PENDING_KEY);
    p = raw ? (JSON.parse(raw) as PendingPay) : null;
  } catch {
    p = null; // unreadable entry: nothing to resume
  }
  if (p && p.subject !== subject) {
    await clearPending();
    return null;
  }
  cached = p;
  return p;
}

/** Synchronous check for the pay buttons, from the last load or save. */
export const isPendingBooking = (bookingId: string) => cached?.booking === bookingId;

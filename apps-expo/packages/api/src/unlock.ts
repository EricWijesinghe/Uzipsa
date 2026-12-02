import type { KeyStore } from './session';

/**
 * M10.2 phone unlock: a PIN, or a fingerprint / face with the PIN as its fallback, in front of the stored session.
 * It stays on the phone: the server only learns the kind (registerStaffDevice / setTeamUnlock). Five wrong PINs wipe
 * the session (`wipe`, a sign-out), so the person signs in again with their usual way in.
 */
export type UnlockKind = 'none' | 'pin' | 'biometric';
export const MAX_PIN_TRIES = 5;
export const PIN_LENGTH = 6;
const PIN_RE = new RegExp(`^\\d{${PIN_LENGTH}}$`);

/** The phone's biometrics: a secure-store item that the OS prompt guards (biometrics.ts); unavailable on the web. */
export interface Biometrics {
  available(): Promise<boolean>;
  /** Stores the marker behind the prompt; throws when the phone refuses (no biometric enrolled, cancelled). */
  enrol(key: string, prompt: string): Promise<void>;
  /** False when cancelled, failed, or invalidated by a biometric change on the phone (then the PIN). */
  check(key: string, prompt: string): Promise<boolean>;
  remove(key: string): Promise<void>;
}

export type PinResult = 'ok' | 'wrong' | 'wiped';

export const validPin = (pin: string) => PIN_RE.test(pin);

/** Compares without stopping at the first different digit. */
function sameText(a: string, b: string): boolean {
  let diff = a.length ^ b.length;
  for (let i = 0; i < Math.max(a.length, b.length); i++) diff |= (a.charCodeAt(i) || 0) ^ (b.charCodeAt(i) || 0);
  return diff === 0;
}

export class AppLock {
  constructor(
    private readonly store: KeyStore,
    private readonly bio: Biometrics,
    private readonly ns: string,
    private readonly wipe: () => Promise<void>,
  ) {}

  private key(k: string) {
    return `${this.ns}.unlock.${k}`;
  }

  async kind(): Promise<UnlockKind> {
    const k = await this.store.get(this.key('kind'));
    // A kind without its PIN (storage half-written) counts as none rather than a lock nobody can open.
    if ((k === 'pin' || k === 'biometric') && (await this.store.get(this.key('pin')))) return k;
    return 'none';
  }

  async triesLeft(): Promise<number> {
    return MAX_PIN_TRIES - Number((await this.store.get(this.key('fails'))) ?? '0');
  }

  /**
   * Sets or replaces the PIN and makes it the unlock. The PIN sits in the Keychain / Keystore like the session it
   * guards; hashing six digits would add nothing against someone who can read that store.
   */
  async setPin(pin: string): Promise<void> {
    if (!validPin(pin)) throw new Error('invalid_pin');
    await this.bio.remove(this.key('bio')).catch(() => undefined);
    await this.store.set(this.key('pin'), pin);
    await this.store.set(this.key('fails'), '0');
    await this.store.set(this.key('kind'), 'pin');
  }

  /** Adds the fingerprint / face on top of a PIN (its fallback). False when the phone has none or the prompt failed. */
  async enableBiometric(prompt: string): Promise<boolean> {
    if (!(await this.store.get(this.key('pin')))) throw new Error('pin_first');
    if (!(await this.bio.available())) return false;
    try {
      await this.bio.enrol(this.key('bio'), prompt);
    } catch {
      return false;
    }
    await this.store.set(this.key('kind'), 'biometric');
    return true;
  }

  async disable(): Promise<void> {
    await this.bio.remove(this.key('bio')).catch(() => undefined);
    for (const k of ['kind', 'pin', 'fails']) await this.store.remove(this.key(k));
  }

  async tryPin(pin: string): Promise<PinResult> {
    const stored = await this.store.get(this.key('pin'));
    if (stored && sameText(pin, stored)) {
      await this.store.set(this.key('fails'), '0');
      return 'ok';
    }
    const fails = MAX_PIN_TRIES - (await this.triesLeft()) + 1;
    if (fails < MAX_PIN_TRIES) {
      await this.store.set(this.key('fails'), String(fails));
      return 'wrong';
    }
    // The fifth wrong PIN: the session goes (signed out on the server too), and the lock with it.
    await this.disable();
    await this.wipe();
    return 'wiped';
  }

  /** The OS prompt; a pass resets the PIN count. */
  async tryBiometric(prompt: string): Promise<boolean> {
    if ((await this.kind()) !== 'biometric') return false;
    const ok = await this.bio.check(this.key('bio'), prompt).catch(() => false);
    if (ok) await this.store.set(this.key('fails'), '0');
    return ok;
  }
}

/** Biometrics for tests and the web: never available. */
export const noBiometrics: Biometrics = {
  available: async () => false,
  enrol: async () => {
    throw new Error('biometrics_unavailable');
  },
  check: async () => false,
  remove: async () => undefined,
};

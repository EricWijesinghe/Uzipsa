import { describe, expect, it, jest } from '@jest/globals';

import { AppLock, MAX_PIN_TRIES, memoryKeyStore, noBiometrics, validPin, type Biometrics } from '../src';

function fakeBio(over: Partial<Biometrics> = {}) {
  const held = new Set<string>();
  const bio: Biometrics = {
    available: async () => true,
    enrol: async (key) => {
      held.add(key);
    },
    check: async (key) => held.has(key),
    remove: async (key) => {
      held.delete(key);
    },
    ...over,
  };
  return { bio, held };
}

function setup(bio: Biometrics = fakeBio().bio) {
  const store = memoryKeyStore();
  const wipe = jest.fn(async () => undefined);
  return { store, wipe, lock: new AppLock(store, bio, 'team', wipe) };
}

describe('AppLock', () => {
  it('starts open and takes only six digits as a PIN', async () => {
    const { lock } = setup();
    expect(await lock.kind()).toBe('none');
    expect(validPin('123456')).toBe(true);
    for (const bad of ['12345', '1234567', '12345a', ' 23456']) expect(validPin(bad)).toBe(false);
    await expect(lock.setPin('1234')).rejects.toThrow('invalid_pin');
    expect(await lock.kind()).toBe('none');
  });

  it('opens with the right PIN and counts wrong ones down', async () => {
    const { lock, store } = setup();
    await lock.setPin('482913');
    expect(await lock.kind()).toBe('pin');
    expect(store.data.get('team.unlock.pin')).toBe('482913');
    expect(await lock.tryPin('000000')).toBe('wrong');
    expect(await lock.triesLeft()).toBe(MAX_PIN_TRIES - 1);
    expect(await lock.tryPin('482913')).toBe('ok');
    expect(await lock.triesLeft()).toBe(MAX_PIN_TRIES);
  });

  it('wipes the session on the fifth wrong PIN and drops the lock', async () => {
    const { lock, wipe, store } = setup();
    await lock.setPin('482913');
    for (let i = 1; i < MAX_PIN_TRIES; i++) expect(await lock.tryPin('111111')).toBe('wrong');
    expect(wipe).not.toHaveBeenCalled();
    expect(await lock.tryPin('111111')).toBe('wiped');
    expect(wipe).toHaveBeenCalledTimes(1);
    expect(await lock.kind()).toBe('none');
    expect([...store.data.keys()].filter((k) => k.startsWith('team.unlock.'))).toEqual([]);
  });

  it('adds the fingerprint on top of a PIN, which stays its fallback', async () => {
    const { bio, held } = fakeBio();
    const { lock } = setup(bio);
    await expect(lock.enableBiometric('p')).rejects.toThrow('pin_first');
    await lock.setPin('482913');
    expect(await lock.enableBiometric('p')).toBe(true);
    expect(await lock.kind()).toBe('biometric');
    expect(await lock.tryBiometric('p')).toBe(true);
    // A new fingerprint on the phone invalidates the stored marker: the PIN still opens.
    held.clear();
    expect(await lock.tryBiometric('p')).toBe(false);
    expect(await lock.tryPin('482913')).toBe('ok');
  });

  it('stays on the PIN when the phone has no biometrics or the prompt fails', async () => {
    const none = setup(noBiometrics);
    await none.lock.setPin('482913');
    expect(await none.lock.enableBiometric('p')).toBe(false);
    expect(await none.lock.kind()).toBe('pin');
    const refused = setup(fakeBio({ enrol: async () => Promise.reject(new Error('cancelled')) }).bio);
    await refused.lock.setPin('482913');
    expect(await refused.lock.enableBiometric('p')).toBe(false);
    expect(await refused.lock.kind()).toBe('pin');
    const thrown = setup(fakeBio({ check: async () => Promise.reject(new Error('KeyPermanentlyInvalidated')) }).bio);
    await thrown.lock.setPin('482913');
    await thrown.lock.enableBiometric('p');
    expect(await thrown.lock.tryBiometric('p')).toBe(false);
  });

  it('reads a kind without its PIN as no lock, and turns off cleanly', async () => {
    const { lock, store } = setup();
    await store.set('team.unlock.kind', 'pin');
    expect(await lock.kind()).toBe('none');
    await lock.setPin('482913');
    await lock.disable();
    expect(await lock.kind()).toBe('none');
    expect(await lock.tryPin('482913')).toBe('wrong');
  });
});

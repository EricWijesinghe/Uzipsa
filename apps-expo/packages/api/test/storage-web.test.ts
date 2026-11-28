import { afterEach, beforeEach, describe, expect, it } from '@jest/globals';

import { Session } from '../src/session';
import { FLUTTER_PREFIX, secureKeyStore, secureStorageReady } from '../src/storage.web';

// The Flutter web console's format (flutter_secure_storage_web 2.1.1), written and read here by a separate, plain
// WebCrypto implementation of the Dart code: Base64 raw key under 'FlutterSecureStorage', each value under
// 'FlutterSecureStorage.<key>' as Base64(iv) + '.' + Base64(ciphertext + 16-byte tag).

const b64 = (bytes: Uint8Array) => btoa(String.fromCharCode(...bytes));
const unb64 = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
const randomKey = () => b64(crypto.getRandomValues(new Uint8Array(32)));
const aes = (rawB64: string) => crypto.subtle.importKey('raw', unb64(rawB64), 'AES-GCM', false, ['encrypt', 'decrypt']);

async function flutterWrite(rawB64: string, value: string): Promise<string> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const sealed = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv },
    await aes(rawB64),
    new TextEncoder().encode(value),
  );
  return `${b64(iv)}.${b64(new Uint8Array(sealed))}`;
}

async function flutterRead(rawB64: string, item: string): Promise<string> {
  const [iv = '', data = ''] = item.split('.');
  const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: unb64(iv) }, await aes(rawB64), unb64(data));
  return new TextDecoder().decode(plain);
}

const data = new Map<string, string>();
const handlers: ((e: { key: string | null }) => void)[] = [];
const g = globalThis as Record<string, unknown>;
let saved: Record<string, unknown>;

beforeEach(() => {
  data.clear();
  handlers.length = 0;
  saved = { localStorage: g.localStorage, addEventListener: g.addEventListener };
  g.localStorage = {
    getItem: (k: string) => data.get(k) ?? null,
    setItem: (k: string, v: string) => void data.set(k, v),
    removeItem: (k: string) => void data.delete(k),
  };
  g.addEventListener = (type: string, h: (e: { key: string | null }) => void) => {
    if (type === 'storage') handlers.push(h);
  };
});

afterEach(() => {
  g.localStorage = saved.localStorage;
  g.addEventListener = saved.addEventListener;
});

describe('web key store in the Flutter console format (B4)', () => {
  it('reads the session a Flutter console left behind: staff stay signed in after the update', async () => {
    const key = randomKey();
    data.set(FLUTTER_PREFIX, key);
    data.set(`${FLUTTER_PREFIX}.console.refresh`, await flutterWrite(key, 'flutter-refresh'));
    data.set(`${FLUTTER_PREFIX}.console.role`, await flutterWrite(key, 'staff_admin'));
    data.set(`${FLUTTER_PREFIX}.console.subject`, await flutterWrite(key, 'u1'));
    const session = new Session(secureKeyStore, 'console');
    await session.restore();
    expect(session.snapshot()).toEqual({ signedIn: true, role: 'staff_admin', subject: 'u1' });
    expect(session.refreshToken).toBe('flutter-refresh');
  });

  it('writes what the Flutter console reads: a server rollback finds the token Expo last rotated', async () => {
    const key = randomKey();
    data.set(FLUTTER_PREFIX, key);
    const session = new Session(secureKeyStore, 'console');
    await session.save({ access_token: 'a2', refresh_token: 'rotated-2', role: 'staff_admin', subject: 'u1' });
    await expect(flutterRead(key, data.get(`${FLUTTER_PREFIX}.console.refresh`) as string)).resolves.toBe('rotated-2');
    await expect(flutterRead(key, data.get(`${FLUTTER_PREFIX}.console.subject`) as string)).resolves.toBe('u1');
    expect(data.has('console.refresh')).toBe(false);
  });

  it('creates the shared key on a first write, in the format Flutter imports', async () => {
    await secureKeyStore.set('console.refresh', '토큰-r1');
    const raw = data.get(FLUTTER_PREFIX) as string;
    expect(unb64(raw)).toHaveLength(32);
    await expect(flutterRead(raw, data.get(`${FLUTTER_PREFIX}.console.refresh`) as string)).resolves.toBe('토큰-r1');
    await expect(secureKeyStore.get('console.refresh')).resolves.toBe('토큰-r1');
    // A fresh IV every write.
    const first = data.get(`${FLUTTER_PREFIX}.console.refresh`);
    await secureKeyStore.set('console.refresh', '토큰-r1');
    expect(data.get(`${FLUTTER_PREFIX}.console.refresh`)).not.toBe(first);
  });

  it('migrates a plain value from an earlier Expo build into the Flutter format', async () => {
    data.set('console.refresh', 'plain-r0');
    await expect(secureKeyStore.get('console.refresh')).resolves.toBe('plain-r0');
    expect(data.has('console.refresh')).toBe(false);
    const raw = data.get(FLUTTER_PREFIX) as string;
    await expect(flutterRead(raw, data.get(`${FLUTTER_PREFIX}.console.refresh`) as string)).resolves.toBe('plain-r0');
  });

  it('reads a value it cannot decrypt as absent, as Flutter does, and removes both forms', async () => {
    data.set(FLUTTER_PREFIX, randomKey());
    data.set(`${FLUTTER_PREFIX}.console.refresh`, await flutterWrite(randomKey(), 'other-key'));
    await expect(secureKeyStore.get('console.refresh')).resolves.toBeNull();
    data.set(`${FLUTTER_PREFIX}.console.role`, 'garbage');
    await expect(secureKeyStore.get('console.role')).resolves.toBeNull();
    data.delete(FLUTTER_PREFIX);
    await expect(secureKeyStore.get('console.refresh')).resolves.toBeNull();
    await expect(secureKeyStore.get('console.subject')).resolves.toBeNull();
    data.set('console.subject', 'x');
    await secureKeyStore.remove('console.refresh');
    await secureKeyStore.remove('console.subject');
    expect([...data.keys()].filter((k) => k.includes('console.refresh') || k === 'console.subject')).toEqual([]);
  });

  it('reports other tabs’ changes under the session’s own key names', () => {
    const seen: (string | null)[] = [];
    secureKeyStore.watch?.((k) => seen.push(k));
    for (const key of [`${FLUTTER_PREFIX}.console.refresh`, FLUTTER_PREFIX, null, 'console.refresh'])
      handlers.forEach((h) => h({ key }));
    expect(seen).toEqual(['console.refresh', null, null, 'console.refresh']);
  });

  it('does nothing without browser storage', async () => {
    g.localStorage = undefined;
    await expect(secureKeyStore.get('console.refresh')).resolves.toBeNull();
    await expect(secureKeyStore.set('console.refresh', 'x')).resolves.toBeUndefined();
    await expect(secureKeyStore.remove('console.refresh')).resolves.toBeUndefined();
  });
});

describe('secureStorageReady', () => {
  it('is false on a plain-http page (no WebCrypto) or without localStorage', () => {
    const subtle = {};
    expect(secureStorageReady({ isSecureContext: true, crypto: { subtle }, localStorage: {} })).toBe(true);
    expect(secureStorageReady({ isSecureContext: false, crypto: { subtle }, localStorage: {} })).toBe(false);
    expect(secureStorageReady({ isSecureContext: false, crypto: {}, localStorage: {} })).toBe(false);
    expect(secureStorageReady({ crypto: { subtle }, localStorage: undefined })).toBe(false);
  });
});

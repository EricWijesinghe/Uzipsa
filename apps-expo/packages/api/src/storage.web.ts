import type { KeyStore } from './session';

/**
 * Web: the Flutter web console's storage format (flutter_secure_storage_web 2.1.1, default options), so staff stay
 * signed in when the Expo bundle replaces the Flutter one, and again if a server rollback brings the Flutter console
 * back: it then finds the token Expo last rotated, never a used one (update path B4, uzipsa-update-path-apps §7.2).
 *
 *   localStorage['FlutterSecureStorage']             Base64 raw AES-GCM-256 key
 *   localStorage['FlutterSecureStorage.<key>']       Base64(iv 12 bytes) + '.' + Base64(ciphertext + tag)
 *
 * The key sits next to the data, so this is obfuscation, not protection: any script on the page can read both. The
 * console's page must carry a strict CSP of its own (README, 보안). A plain `<key>` item from earlier Expo builds is
 * moved into this format on first read. `watch` follows other tabs, so a sign-out or rotation reaches every tab.
 */

export const FLUTTER_PREFIX = 'FlutterSecureStorage';
const IV_BYTES = 12;

/**
 * False on a page that cannot keep a session: plain http on a LAN address (no WebCrypto outside a secure context) or
 * no localStorage. Screens show "open the https address" instead of a sign-in that would fail after the server has
 * already issued tokens.
 */
export function secureStorageReady(
  g: { isSecureContext?: boolean; crypto?: { subtle?: unknown }; localStorage?: unknown } = globalThis,
): boolean {
  return g.isSecureContext !== false && !!g.crypto?.subtle && !!g.localStorage;
}

const storage = () => globalThis.localStorage;
const subtle = () => globalThis.crypto.subtle;

const toB64 = (bytes: Uint8Array) => btoa(Array.from(bytes, (b) => String.fromCharCode(b)).join(''));
const fromB64 = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

/** The shared AES key, created (as Flutter does) on the first write when none exists yet. */
async function aesKey(create: boolean): Promise<CryptoKey | null> {
  const ls = storage();
  if (!ls.getItem(FLUTTER_PREFIX)) {
    if (!create) return null;
    const fresh = await subtle().generateKey({ name: 'AES-GCM', length: 256 }, true, ['encrypt', 'decrypt']);
    const raw = toB64(new Uint8Array(await subtle().exportKey('raw', fresh)));
    // Another tab may have created one meanwhile: keep the first, so its items stay readable.
    if (!ls.getItem(FLUTTER_PREFIX)) ls.setItem(FLUTTER_PREFIX, raw);
  }
  const raw = ls.getItem(FLUTTER_PREFIX) as string;
  return subtle().importKey('raw', fromB64(raw), { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
}

/** Flutter's write: a random 12-byte IV per value. */
export async function encryptValue(value: string): Promise<string> {
  const key = (await aesKey(true)) as CryptoKey;
  const iv = globalThis.crypto.getRandomValues(new Uint8Array(IV_BYTES));
  const sealed = await subtle().encrypt({ name: 'AES-GCM', iv }, key, new TextEncoder().encode(value));
  return `${toB64(iv)}.${toB64(new Uint8Array(sealed))}`;
}

/** Flutter's read: a value that does not decrypt (other key, damaged) reads as absent, as it does there. */
async function decryptValue(item: string): Promise<string | null> {
  try {
    const key = await aesKey(false);
    const [iv, data] = item.split('.');
    if (!key || !iv || !data) return null;
    const plain = await subtle().decrypt({ name: 'AES-GCM', iv: fromB64(iv) }, key, fromB64(data));
    return new TextDecoder().decode(plain);
  } catch {
    return null;
  }
}

const itemKey = (key: string) => `${FLUTTER_PREFIX}.${key}`;

export const secureKeyStore: KeyStore = {
  async get(key) {
    const ls = storage();
    if (!ls) return null;
    const item = ls.getItem(itemKey(key));
    if (item !== null) return decryptValue(item);
    const legacy = ls.getItem(key);
    if (legacy === null) return null;
    await secureKeyStore.set(key, legacy);
    return legacy;
  },
  async set(key, value) {
    const ls = storage();
    if (!ls) return;
    ls.setItem(itemKey(key), await encryptValue(value));
    ls.removeItem(key);
  },
  async remove(key) {
    const ls = storage();
    ls?.removeItem(itemKey(key));
    ls?.removeItem(key);
  },
  watch: (onChange) =>
    globalThis.addEventListener?.('storage', (e) => {
      const k = e.key;
      if (k === null || k === FLUTTER_PREFIX) onChange(null);
      else onChange(k.startsWith(`${FLUTTER_PREFIX}.`) ? k.slice(FLUTTER_PREFIX.length + 1) : k);
    }),
};

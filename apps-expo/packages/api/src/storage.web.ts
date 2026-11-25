import type { KeyStore } from './session';

/** Web: browser storage, as the Flutter web build did; the server's CSP guards the page. */
export const secureKeyStore: KeyStore = {
  get: async (key) => globalThis.localStorage?.getItem(key) ?? null,
  set: async (key, value) => globalThis.localStorage?.setItem(key, value),
  remove: async (key) => globalThis.localStorage?.removeItem(key),
};

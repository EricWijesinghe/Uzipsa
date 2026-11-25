import type { KeyStore } from './session';

/**
 * Web: browser storage, as the Flutter web build did. Any script running on the page can read it, so the console's
 * page must carry a strict CSP of its own (no inline script, no third-party script origins): see README, 보안.
 * `watch` follows other tabs, so a sign-out or token rotation in one tab reaches the rest.
 */
export const secureKeyStore: KeyStore = {
  get: async (key) => globalThis.localStorage?.getItem(key) ?? null,
  set: async (key, value) => globalThis.localStorage?.setItem(key, value),
  remove: async (key) => globalThis.localStorage?.removeItem(key),
  watch: (onChange) => globalThis.addEventListener?.('storage', (e) => onChange(e.key)),
};

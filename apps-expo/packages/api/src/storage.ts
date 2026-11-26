import * as SecureStore from 'expo-secure-store';

import type { KeyStore } from './session';

/** Native: Keychain / Keystore through expo-secure-store. The web build uses storage.web.ts. */
export const secureKeyStore: KeyStore = {
  get: (key) => SecureStore.getItemAsync(key),
  set: (key, value) => SecureStore.setItemAsync(key, value),
  remove: (key) => SecureStore.deleteItemAsync(key),
};

/** Phones always have the Keychain / Keystore; the web check is in storage.web.ts. */
export const secureStorageReady = () => true;

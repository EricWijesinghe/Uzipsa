import * as LocalAuthentication from 'expo-local-authentication';
import * as SecureStore from 'expo-secure-store';

import type { Biometrics } from './unlock';

/**
 * Native: the marker is a secure-store item with `requireAuthentication`, so reading it needs the phone's fingerprint
 * or face prompt, and a change of the phone's enrolled biometrics invalidates it (the lock then asks for the PIN).
 * The web build uses biometrics.web.ts. Not in the package index: only the apps that link the native module (console,
 * team) import it as `@uzipsa/api/src/biometrics`, so the customer app never loads it.
 */
export const nativeBiometrics: Biometrics = {
  available: async () =>
    (await LocalAuthentication.hasHardwareAsync()) &&
    (await LocalAuthentication.isEnrolledAsync()) &&
    SecureStore.canUseBiometricAuthentication(),
  enrol: (key, prompt) =>
    SecureStore.setItemAsync(key, '1', { requireAuthentication: true, authenticationPrompt: prompt }),
  check: async (key, prompt) => {
    try {
      return (
        (await SecureStore.getItemAsync(key, { requireAuthentication: true, authenticationPrompt: prompt })) === '1'
      );
    } catch {
      return false;
    }
  },
  remove: (key) => SecureStore.deleteItemAsync(key),
};

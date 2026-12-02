// Console apps (M5.1): passkeys through the platform (iOS AuthenticationServices, Android Credential Manager), for the
// work host the app is tied to by associated domains / Digital Asset Links (server: feature.native_passkeys).

import { NativeModules } from 'react-native';
import { Passkey, type PasskeyCreateRequest, type PasskeyGetRequest } from 'react-native-passkey';

import { setNativePasskeys } from '@uzipsa/api';

/** Installs the platform passkey API when the native module is in the binary (never in tests or Expo Go). */
export function installPasskeys(): void {
  if (!NativeModules.Passkey) return;
  setNativePasskeys({
    supported: () => Passkey.isSupported(),
    // The server's options are WebAuthn JSON already (base64url binaries), the shape the module takes.
    get: (request) => Passkey.get(request as unknown as PasskeyGetRequest),
    create: (request) => Passkey.create(request as unknown as PasskeyCreateRequest),
  });
}

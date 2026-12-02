// M10.2 앱 잠금 (feature.sign_in_choices): the console app on a phone asks for its PIN or fingerprint / face before
// the stored session opens. The web console has none (no phone keystore there), so the gate only runs on iOS / Android.

import type { ReactNode } from 'react';
import { Platform } from 'react-native';

import { AppLock, logout, secureKeyStore, useSession, type Api } from '@uzipsa/api';
import { nativeBiometrics } from '@uzipsa/api/src/biometrics';
import { useT, type T } from '@uzipsa/i18n';
import { LockGate, type LockLabels, type UnlockSetupLabels } from '@uzipsa/ui';

export const lockSupported = () => Platform.OS === 'ios' || Platform.OS === 'android';

/** One lock per app: the session namespace is the console's, and a fifth wrong PIN signs out on the server too. */
export const createConsoleLock = (api: Api) =>
  new AppLock(secureKeyStore, nativeBiometrics, 'console', () => logout(api));

export const lockLabels = (t: T): LockLabels => ({
  title: t('lockTitle'),
  pinHint: t('lockPinHint'),
  wrong: t('lockWrong'),
  biometric: t('lockBiometric'),
  prompt: t('lockPrompt'),
});

export const setupLabels = (t: T): UnlockSetupLabels => ({
  state: { none: t('lockStateNone'), pin: t('lockStatePin'), biometric: t('lockStateBiometric') },
  setPin: t('lockSetPin'),
  pin: t('lockPin'),
  pinAgain: t('lockPinAgain'),
  mismatch: t('lockMismatch'),
  save: t('lockSave'),
  biometric: t('lockUseBiometric'),
  off: t('lockOff'),
});

export function ConsoleLockGate({ lock, children }: { lock: AppLock; children: ReactNode }) {
  const { t } = useT();
  const { signedIn } = useSession();
  if (!lockSupported()) return <>{children}</>;
  return (
    <LockGate lock={lock} active={signedIn} labels={lockLabels(t)}>
      {children}
    </LockGate>
  );
}

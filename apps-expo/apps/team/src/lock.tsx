// M10.2 앱 잠금 (feature.sign_in_choices): the team app asks for its PIN or fingerprint / face before the stored session
// opens; when the office requires a lock (auth_min_team = unlock), a phone without one sets it up before the tabs.

import { useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useState, type ReactNode } from 'react';

import {
  AppLock,
  logout,
  setTeamUnlock,
  teamSignInPolicy,
  useApi,
  useSession,
  type Api,
  type UnlockKind,
} from '@uzipsa/api';
import { nativeBiometrics } from '@uzipsa/api/src/biometrics';
import { useT, type T as Translate } from '@uzipsa/i18n';
import { LockGate, UnlockSetup, light, useToast, type LockLabels, type UnlockSetupLabels } from '@uzipsa/ui';

import { teamKeys } from './api';
import { Card, SoftButton, T, TeamScreen } from './kit';
import { appStore } from './store';

/** A fifth wrong PIN signs out on the server too. */
export const createTeamLock = (api: Api) => new AppLock(appStore(), nativeBiometrics, 'team', () => logout(api));

export const lockLabels = (t: Translate): LockLabels => ({
  title: t('lockTitle'),
  pinHint: t('lockPinHint'),
  wrong: t('lockWrong'),
  biometric: t('lockBiometric'),
  prompt: t('lockPrompt'),
});

const setupLabels = (t: Translate): UnlockSetupLabels => ({
  state: { none: t('lockStateNone'), pin: t('lockStatePin'), biometric: t('lockStateBiometric') },
  setPin: t('lockSetPin'),
  pin: t('lockPin'),
  pinAgain: t('lockPinAgain'),
  mismatch: t('lockMismatch'),
  save: t('lockSave'),
  biometric: t('lockUseBiometric'),
  off: t('lockOff'),
  cancel: t('tmCancel'),
});

export const unlockPolicyKey = [...teamKeys.all, 'sign-in'] as const;

/** The office's rule; off (404) or offline reads as "not required". */
export function useUnlockPolicy(enabled = true) {
  const api = useApi();
  return useQuery({ queryKey: unlockPolicyKey, queryFn: () => teamSignInPolicy(api), enabled, retry: false });
}

export function TeamLockGate({ lock, children }: { lock: AppLock; children: ReactNode }) {
  const { t } = useT();
  const { signedIn } = useSession();
  return (
    <LockGate lock={lock} active={signedIn} labels={lockLabels(t)}>
      {children}
    </LockGate>
  );
}

/** The card on 내 정보 (and the whole screen while a required lock is missing). */
export function AppLockCard({ onKind }: { onKind?: (k: UnlockKind) => void }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const lock = useMemo(() => createTeamLock(api), [api]);
  const policy = useUnlockPolicy();
  const [kind, setKind] = useState<UnlockKind>('none');
  const [bio, setBio] = useState(false);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    void lock.kind().then(setKind);
    nativeBiometrics
      .available()
      .then(setBio)
      .catch(() => setBio(false));
  }, [lock]);
  if (!policy.isSuccess) return null;
  const apply = async (change: () => Promise<boolean>, next: UnlockKind) => {
    setBusy(true);
    try {
      if (!(await change())) return;
      setKind(next);
      onKind?.(next);
      await setTeamUnlock(api, next, appStore());
      toast(t('lockSaved'));
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Card>
      <T variant="label" color={light.inkMuted}>
        {t('lockCardTitle')}
      </T>
      {policy.data.unlock_required && kind === 'none' ? <T color={light.danger}>{t('lockRequired')}</T> : null}
      <UnlockSetup
        kind={kind}
        biometricAvailable={bio}
        labels={setupLabels(t)}
        required={policy.data.unlock_required}
        busy={busy}
        onPin={(pin) => void apply(() => lock.setPin(pin).then(() => true), 'pin')}
        onBiometric={() =>
          void apply(async () => {
            const ok = await lock.enableBiometric(t('lockPrompt'));
            if (!ok) toast(t('lockBioFailed'));
            return ok;
          }, 'biometric')
        }
        onOff={() => void apply(() => lock.disable().then(() => true), 'none')}
      />
    </Card>
  );
}

/** While the office requires a lock and this phone has none, only the set-up shows; the tabs follow once it is set. */
export function RequireUnlock({ children }: { children: ReactNode }) {
  const api = useApi();
  const lock = useMemo(() => createTeamLock(api), [api]);
  const policy = useUnlockPolicy();
  const { t } = useT();
  const [kind, setKind] = useState<UnlockKind | null>(null);
  useEffect(() => {
    void lock.kind().then(setKind);
  }, [lock]);
  if (policy.data?.unlock_required !== true || kind === null || kind !== 'none') return <>{children}</>;
  // A screen of its own with a title, and a way out for someone who should not set a lock on this phone.
  return (
    <TeamScreen title={t('lockCardTitle')}>
      <AppLockCard onKind={setKind} />
      <SoftButton label={t('tmSignOut')} onPress={() => void logout(api)} />
    </TeamScreen>
  );
}

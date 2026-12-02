// 로그인 방식 (M10.2, feature.sign_in_choices): the role's minimum sign-in, the factor asked first, the phones signed in
// to the console app, and (in the phone app) its PIN or fingerprint / face lock. Off, the server answers 404 and the
// card does not show (the developer sees it first, as the switch's self-test).

import { useEffect, useMemo, useState } from 'react';
import { Platform, StyleSheet, View } from 'react-native';

import {
  COOKIE_REFRESH,
  forgetStaffDevice,
  mySignIn,
  registerStaffDevice,
  setSignInPreferred,
  useApi,
  type MySignIn,
  type SignInDevice,
  type UnlockKind,
} from '@uzipsa/api';
import { nativeBiometrics } from '@uzipsa/api/src/biometrics';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { FilterChips, TextButton, UnlockSetup, space, useToast } from '@uzipsa/ui';

import { Card, Muted, useAdmin, useRun } from '../kit';
import { createConsoleLock, lockSupported, setupLabels } from '../lock';
import { atLabel } from './intake-card';

export const SIGN_IN_KEY = ['me-sign-in'];

type Preferred = 'auto' | 'totp' | 'passkey';

export function SignInCard() {
  const q = useAdmin(SIGN_IN_KEY, mySignIn);
  // Off (404) or not loaded yet: nothing to show; the security card above still works as before.
  return q.isSuccess ? <SignIn m={q.data} /> : null;
}

function SignIn({ m }: { m: MySignIn }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const options: { key: Preferred; label: string }[] = [
    { key: 'auto', label: t('sicPreferAuto') },
    { key: 'totp', label: t('sicFactor_totp') },
    ...(m.passkeys_allowed ? [{ key: 'passkey' as const, label: t('sicFactor_passkey') }] : []),
  ];
  return (
    <Card title={t('sicTitle')}>
      <Muted>{t('sicMinimum', { factor: t(`sicFactor_${m.minimum}` as MessageKey) })}</Muted>
      {m.meets ? null : <Muted>{t('sicBelow')}</Muted>}
      {m.passkey_due ? <Muted>{t('sicPasskeyDue')}</Muted> : null}
      <Muted>{t('sicPreferred')}</Muted>
      <FilterChips
        inset={0}
        options={options}
        value={m.preferred ?? 'auto'}
        onChange={(v) => void run(() => setSignInPreferred(api, v === 'auto' ? null : v), { done: 'cDone' })}
      />
      <Muted>{t('sicPhones')}</Muted>
      <PhoneList
        devices={m.devices}
        label={t('sicForget')}
        busy={busy}
        onSignOut={(id) => void run(() => forgetStaffDevice(api, id), { done: 'cDone' })}
      />
      {lockSupported() ? <AppLockSetup /> : null}
    </Card>
  );
}

/** A staff member's console phones; a signed-in one can be signed out from here (own) or the account sheet (admin). */
export function PhoneList({
  devices,
  label,
  busy,
  onSignOut,
}: {
  devices: SignInDevice[];
  label: string;
  busy: boolean;
  onSignOut: (id: string) => void;
}) {
  const { t, lang } = useT();
  if (devices.length === 0) return <Muted>{t('sicNoPhones')}</Muted>;
  return (
    <View style={s.list}>
      {devices.map((d) => (
        <View key={d.id} style={s.row}>
          <Muted>
            {d.signed_in
              ? t('sicPhoneLine', {
                  platform: d.platform === 'ios' ? 'iPhone' : 'Android',
                  unlock: t(`sicUnlock_${d.unlock_kind}` as MessageKey),
                  when: atLabel(d.last_seen_at, lang),
                })
              : t('sicPhoneOut')}
          </Muted>
          {d.signed_in ? <TextButton label={label} onPress={() => onSignOut(d.id)} disabled={busy} /> : null}
        </View>
      ))}
    </View>
  );
}

/** This phone's lock: kept on the phone, then recorded on the server with the session it guards. */
function AppLockSetup() {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const lock = useMemo(() => createConsoleLock(api), [api]);
  const [kind, setKind] = useState<UnlockKind>('none');
  const [bio, setBio] = useState(false);
  useEffect(() => {
    void lock.kind().then(setKind);
    nativeBiometrics
      .available()
      .then(setBio)
      .catch(() => setBio(false));
  }, [lock]);
  const record = (k: UnlockKind) =>
    run(
      async () => {
        const refresh = api.session.refreshToken;
        if (!refresh || refresh === COOKIE_REFRESH) return;
        await registerStaffDevice(api, {
          platform: Platform.OS === 'ios' ? 'ios' : 'android',
          unlock_kind: k,
          refresh_token: refresh,
        });
      },
      { done: 'lockSaved' },
    );
  return (
    <View style={s.lock}>
      <Muted>{t('lockCardTitle')}</Muted>
      <UnlockSetup
        kind={kind}
        biometricAvailable={bio}
        labels={setupLabels(t)}
        busy={busy}
        onPin={(pin) =>
          void lock.setPin(pin).then(() => {
            setKind('pin');
            return record('pin');
          })
        }
        onBiometric={() =>
          void lock.enableBiometric(t('lockPrompt')).then((ok) => {
            if (!ok) return toast(t('lockBioFailed'));
            setKind('biometric');
            return record('biometric');
          })
        }
        onOff={() =>
          void lock.disable().then(() => {
            setKind('none');
            return record('none');
          })
        }
      />
    </View>
  );
}

const s = StyleSheet.create({
  list: { gap: space.xs },
  row: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: space.sm, flexWrap: 'wrap' },
  lock: { gap: space.sm, marginTop: space.sm },
});

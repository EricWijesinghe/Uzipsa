// 로그인 보안 (내 계정): the authenticator app, recovery codes and, for the developer and admins, passkeys on this
// browser. Every change asks for a step-up first (the server decides), so a borrowed session cannot add a factor.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  addPasskey,
  mfaStatus,
  passkeysSupported,
  removePasskey,
  renewRecoveryCodes,
  totpDisable,
  totpEnable,
  totpSetup,
  useApi,
  type MfaStatus,
  type TotpSetup,
} from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { InfoRow, SecondaryButton, StatusPill, TextButton, Txt, light, space } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Loaded, Muted, str, useAdmin, useRun } from '../kit';
import { RecoveryCodes, TotpSetupForm } from '../mfa';

export const MFA_KEY = ['me-mfa'];

export function SecurityCard() {
  const status = useAdmin(MFA_KEY, mfaStatus);
  return <Loaded query={status}>{(m) => <Security m={m} />}</Loaded>;
}

function Security({ m }: { m: MfaStatus }) {
  const { t } = useT();
  const [codes, setCodes] = useState<string[]>([]);
  const show = (next: string[]) => (next.length > 0 ? setCodes(next) : undefined);
  return (
    <Card
      title={t('mfTitle')}
      right={
        <StatusPill tone={m.methods.length > 0 ? 'paid' : 'done'} label={t(m.methods.length > 0 ? 'mfOn' : 'mfOff')} />
      }
    >
      <Muted>{t(m.required ? 'mfRequired' : 'mfIntro')}</Muted>
      {codes.length > 0 ? (
        <RecoveryCodes codes={codes} onDone={() => setCodes([])} />
      ) : (
        <>
          <TotpRow m={m} onCodes={show} />
          {m.passkeys_allowed ? <Passkeys m={m} onCodes={show} /> : null}
          {m.methods.length > 0 ? <RecoveryRow m={m} onCodes={show} /> : null}
        </>
      )}
    </Card>
  );
}

function TotpRow({ m, onCodes }: { m: MfaStatus; onCodes: (c: string[]) => void }) {
  const { t, error } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [setup, setSetup] = useState<TotpSetup | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  const [ask, setAsk] = useState(false);
  const start = async () => {
    const s = await run(() => totpSetup(api));
    if (s) setSetup(s);
  };
  const confirm = async (code: string) => {
    setFailure(null);
    const out = await run(() => totpEnable(api, code), {
      done: 'mfTotpDone',
      failure: (e) => {
        setFailure(error(e));
        return '';
      },
    });
    if (out === undefined) return;
    setSetup(null);
    onCodes(out);
  };
  const stop = async () => {
    await run(() => totpDisable(api), { done: 'cDone' });
    setAsk(false);
  };
  if (setup) return <TotpSetupForm setup={setup} onCode={(c) => void confirm(c)} busy={busy} failure={failure} />;
  return (
    <View style={s.gap}>
      <InfoRow label={t('mfTotp')} value={t(m.totp ? 'mfOn' : 'mfOff')} />
      {m.totp ? (
        <TextButton label={t('mfTotpStop')} onPress={() => setAsk(true)} color={light.danger} />
      ) : (
        <SecondaryButton label={t('mfTotpStart')} onPress={() => void start()} disabled={busy} />
      )}
      <GlassDialog
        visible={ask}
        title={t('mfTotpStop')}
        body={t('mfTotpStopBody')}
        confirmLabel={t('mfTotpStop')}
        danger
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setAsk(false)}
        onConfirm={() => void stop()}
      />
    </View>
  );
}

function Passkeys({ m, onCodes }: { m: MfaStatus; onCodes: (c: string[]) => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [name, setName] = useState('');
  const supported = passkeysSupported();
  const add = async () => {
    const out = await run(() => addPasskey(api, name.trim()), { done: 'mfPasskeyAdded' });
    if (out === undefined) return;
    setName('');
    onCodes(out);
  };
  return (
    <View style={s.gap}>
      <Txt variant="label" color={light.inkSoft}>
        {t('mfPasskeys')}
      </Txt>
      {m.passkeys.length === 0 ? <Muted>{t('mfPasskeyNone')}</Muted> : null}
      {m.passkeys.map((p) => (
        <View key={p.id} style={s.row}>
          <View style={s.grow}>
            <Txt>{p.name}</Txt>
            <Muted>
              {[p.host, p.last_used_at ? t('mfLastUsed', { date: p.last_used_at.slice(0, 10) }) : '']
                .filter(Boolean)
                .join(' · ')}
            </Muted>
          </View>
          <TextButton
            label={t('mfPasskeyRemove')}
            color={light.danger}
            disabled={busy}
            onPress={() => void run(() => removePasskey(api, str(p.id)), { done: 'cDone' })}
          />
        </View>
      ))}
      {supported ? (
        <>
          <LabeledField
            label={t('mfPasskeyName')}
            placeholder={t('mfPasskeyNameHint')}
            value={name}
            onChangeText={setName}
            maxLength={60}
          />
          <SecondaryButton label={t('mfPasskeyAdd')} onPress={() => void add()} disabled={busy} />
        </>
      ) : (
        <Muted>{t('mfPasskeyUnsupported')}</Muted>
      )}
    </View>
  );
}

function RecoveryRow({ m, onCodes }: { m: MfaStatus; onCodes: (c: string[]) => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const renew = async () => {
    const out = await run(() => renewRecoveryCodes(api));
    if (out) onCodes(out);
  };
  return (
    <View style={s.gap}>
      <InfoRow label={t('mfRecovery')} value={t('mfRecoveryLeft', { count: m.recovery_codes_left })} />
      <SecondaryButton label={t('mfRecoveryRenew')} onPress={() => void renew()} disabled={busy} />
    </View>
  );
}

const s = StyleSheet.create({
  gap: { gap: space.sm },
  row: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  grow: { flex: 1 },
});

// Developer-only console pieces (plan §5, §7.8). The staff and admin native builds resolve this folder to
// src/stubs/dev (metro.config.js), so none of it ships in a store binary; the CI bundle check looks for the marker.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminFeatures, deleteTeamReview, isApiError, putTeamReview, setFeature, useApi } from '@uzipsa/api';
import { phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { SecondaryButton, TextButton, light, space, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Muted, ToggleRow, useAdmin, useRun } from '../../kit';

/** Found in a bundle only when this folder was built in (scripts/check-console-bundles.mjs). */
export const DEV_MARK = '__DEV_ONLY__';

/** Server switches (`feature.<name>`) in the order the card lists them: name, label, hint. */
const SWITCHES: readonly [string, MessageKey, MessageKey][] = [
  ['staff_mfa', 'mfDevSwitch', 'mfDevHint'],
  ['phone_orders', 'phnDevSwitch', 'phnDevHint'],
  ['intake_link', 'itkSwitch', 'itkSwitchHint'],
  ['sms.customer', 'smsDevSwitch', 'smsDevHint'],
  ['team_app', 'teamAppSwitch', 'teamAppHint'],
  ['leads', 'ldDevSwitch', 'ldDevHint'],
  ['sms.worker', 'wkSmsSwitch', 'wkSmsHint'],
  ['native_passkeys', 'npkSwitch', 'npkHint'],
];

/** 개발자 설정: the feature switches, seen only by the developer (the developer lock itself is permanent, never a switch). */
export function DeveloperGuardSection() {
  const { t } = useT();
  const api = useApi();
  const { run } = useRun();
  const f = useAdmin(['features'], adminFeatures).data;
  if (f?.viewer_is_developer !== true) return null;
  return (
    <Card title={t('devGuardTitle')}>
      {SWITCHES.map(([name, label, hint]) => (
        <ToggleRow
          key={name}
          label={t(label)}
          hint={t(hint)}
          value={f.features?.[name] === true}
          onChange={(v) => void run(() => setFeature(api, name, v), { done: 'cSaved' })}
        />
      ))}
    </Card>
  );
}

/** Developer only: a fixed phone and code that sign app reviewers in as the demo crew (demo jobs only). */
export function TeamReviewCard() {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const save = () => {
    if (!/^\d{6}$/.test(code) || phoneDigits(phone).length < 9) return toast(t('cInvalidValue'));
    void run(() => putTeamReview(api, { phone: phoneDigits(phone), code }), {
      done: 'cSetupSaved',
      failure: (e) => (isApiError(e, 'phone_in_use') ? t('cReviewPhoneInUse') : null),
    });
  };
  return (
    <Card title={t('tdReviewTitle')}>
      <Muted>{t('tdReviewHint')}</Muted>
      <LabeledField label={t('cReviewPhone')} value={phone} onChangeText={setPhone} keyboardType="phone-pad" />
      <LabeledField
        label={t('cReviewCode')}
        value={code}
        onChangeText={setCode}
        keyboardType="number-pad"
        maxLength={6}
      />
      <View style={s.buttons}>
        <SecondaryButton label={t('cReviewEnable')} onPress={save} disabled={busy} />
        <TextButton
          label={t('cSetupClear')}
          color={light.danger}
          disabled={busy}
          onPress={() => void run(() => deleteTeamReview(api), { done: 'cSetupSaved' })}
        />
      </View>
    </Card>
  );
}

const s = StyleSheet.create({
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
});

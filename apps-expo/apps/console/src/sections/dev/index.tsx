// Developer-only console pieces (plan §5, §7.8). The staff and admin native builds resolve this folder to
// src/stubs/dev (metro.config.js), so none of it ships in a store binary; the CI bundle check looks for the marker.

import { useState, type ComponentType } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminFeatures, isApiError, useApi } from '@uzipsa/api';
import {
  breachTest,
  consoleAppKeys,
  customerWebCheck,
  deleteTeamReview,
  putConsoleAppKeys,
  putTeamReview,
  setFeature,
} from '@uzipsa/api/src/developer';
import { phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { SecondaryButton, TextButton, light, space, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, ToggleRow, useAdmin, useRun } from '../../kit';
import CutoverScreen from './cutover';
import GlassPreviewScreen from './glass-preview';
import ServerScreen from './server';
import SetupWizardScreen from './setup';

/** Found in a bundle only when this folder was built in (scripts/check-console-bundles.mjs). */
export const DEV_MARK = '__DEV_ONLY__';

/** Developer screens by section slug (nav.ts `devOnly` rows); the only import of them outside tests. */
export const DEV_SCREENS: Record<string, ComponentType> = {
  server: ServerScreen,
  setup: SetupWizardScreen,
  // M7.5: the cutover checklist per old system and the old-domain 301 list.
  cutover: CutoverScreen,
  // Every liquid glass control on one page, for review.
  'glass-preview': GlassPreviewScreen,
};

/** Server switches (`feature.<name>`) in the order the card lists them: name, label, hint. */
const SWITCHES: readonly [string, MessageKey, MessageKey][] = [
  ['staff_mfa', 'mfDevSwitch', 'mfDevHint'],
  ['phone_orders', 'phnDevSwitch', 'phnDevHint'],
  ['intake_link', 'itkSwitch', 'itkSwitchHint'],
  ['sms.customer', 'smsDevSwitch', 'smsDevHint'],
  ['team_app', 'teamAppSwitch', 'teamAppHint'],
  ['leads', 'ldDevSwitch', 'ldDevHint'],
  ['sms.worker', 'wkSmsSwitch', 'wkSmsHint'],
  ['call_desk', 'cdDevSwitch', 'cdDevHint'],
  ['native_passkeys', 'npkSwitch', 'npkHint'],
  ['legacy_admin_off', 'legacyOffSwitch', 'legacyOffHint'],
  ['company_vault', 'vltDevSwitch', 'vltDevHint'],
  ['sign_in_choices', 'sicSwitch', 'sicHint'],
  ['autofill_links', 'afSwitch', 'afHint'],
  ['access_review', 'arSwitch', 'arSwitchHint'],
  ['breach_check', 'brSwitch', 'brHint'],
  ['import.counselor', 'imcDevSwitch', 'imcDevHint'],
  ['import.brain', 'imbDevSwitch', 'imbDevHint'],
  ['import.cleanus', 'imclDevSwitch', 'imclDevHint'],
  ['customer_web_expo', 'cwSwitch', 'cwHint'],
  ['pay_now_discounts', 'pnDevSwitch', 'pnDevHint'],
  ['cutover_tools', 'cutSwitch', 'cutSwitchHint'],
  ['app_intake', 'cxIntakeSwitch', 'cxIntakeSwitchHint'],
  ['booking_timeline', 'cxTimelineSwitch', 'cxTimelineSwitchHint'],
  ['alias_lookup', 'cxAliasSwitch', 'cxAliasSwitchHint'],
  ['office_money', 'omDevSwitch', 'omDevHint'],
  ['account_control', 'accDevSwitch', 'accDevHint'],
  ['password_link', 'pwlDevSwitch', 'pwlDevHint'],
  ['auto_refund', 'arfDevSwitch', 'arfDevHint'],
  ['customer_glass', 'cgDevSwitch', 'cgDevHint'],
];

/** 개발자 설정: the feature switches, seen only by the developer (the developer lock itself is permanent, never a switch). */
export function DeveloperGuardSection() {
  const { t } = useT();
  const api = useApi();
  const { run } = useRun();
  const f = useAdmin(['features'], adminFeatures).data;
  if (f?.viewer_is_developer !== true) return null;
  return (
    <>
      <Card title={t('devGuardTitle')}>
        {SWITCHES.map(([name, label, hint]) => (
          <ToggleRow
            key={name}
            label={t(label)}
            hint={t(hint)}
            value={f.features?.[name] === true}
            onChange={(v) =>
              void run(() => setFeature(api, name, v), {
                done: 'cSaved',
                // The former console closes only through the developer host (its self-test).
                // Each self-test refusal has its own err_<code> text; null falls back to it.
                failure: (e) => (isApiError(e, 'dev_host_required') ? t('legacyOffDevHost') : null),
              })
            }
          />
        ))}
        <BreachTest />
        <CustomerWebCheck />
      </Card>
      <ConsoleKeys />
    </>
  );
}

/** M10.3 self-test: a known-breached word must come back as a hit before breach_check may go on. */
function BreachTest() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const toast = useToast();
  const test = async () => {
    const r = await run(() => breachTest(api));
    if (r) toast(t(r.hit ? 'brTestHit' : r.reachable ? 'brTestMiss' : 'brTestDown'));
  };
  return (
    <View style={s.buttons}>
      <TextButton label={t('brTest')} onPress={() => void test()} disabled={busy} />
    </View>
  );
}

/** M6.1 self-test: the web server must serve the Expo customer export before customer_web_expo may go on. */
function CustomerWebCheck() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const toast = useToast();
  const check = async () => {
    const r = await run(() => customerWebCheck(api));
    if (r) toast(t(r.ok ? 'cwTestOk' : 'cwTestFail'));
  };
  return (
    <View style={s.buttons}>
      <TextButton label={t('cwTest')} onPress={() => void check()} disabled={busy} />
    </View>
  );
}

/** Fingerprints typed one per line (commas and spaces work too). */
const fingerprintLines = (text: string) => text.split(/[\s,]+/).filter((l) => l !== '');

/** The console apps' Play app-signing keys: the only certificates their passkeys trust (feature.native_passkeys). */
function ConsoleKeys() {
  const keys = useAdmin(['console-app-keys'], consoleAppKeys);
  return <Loaded query={keys}>{(k) => <ConsoleKeysForm saved={k.android_cert_sha256} />}</Loaded>;
}

function ConsoleKeysForm({ saved }: { saved: string[] }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [text, setText] = useState(saved.join('\n'));
  return (
    <Card title={t('npkKeysTitle')}>
      <LabeledField
        label={t('npkKeysTitle')}
        hint={t('npkKeysHint')}
        value={text}
        onChangeText={setText}
        multiline
        autoCapitalize="characters"
        autoCorrect={false}
      />
      <View style={s.buttons}>
        <SecondaryButton
          label={t('npkKeysSave')}
          disabled={busy}
          onPress={() =>
            void run(() => putConsoleAppKeys(api, { android_cert_sha256: fingerprintLines(text) }), {
              done: 'cSetupSaved',
            })
          }
        />
      </View>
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

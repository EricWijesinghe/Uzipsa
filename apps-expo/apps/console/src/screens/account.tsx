// 내 계정: password change (needs only the current password), and for the developer the alert phone, sign out
// everywhere and handing the developer role to another admin (with that admin's email typed out). Nobody claims the
// role here: setup names the first admin, and the server shell (owner-reset) recovers it. Developer actions ask for
// the password again through the step-up dialog.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  changePassword,
  logout,
  myAccount,
  setAlertPhone,
  signOutEverywhere,
  staffList,
  transferOwner,
  useApi,
  type Json,
} from '@uzipsa/api';
import { isMobile, phoneDigits } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import {
  FilterChips,
  InfoRow,
  PrimaryButton,
  SecondaryButton,
  StatusPill,
  Txt,
  light,
  space,
  useToast,
} from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Loaded, Muted, Screen, str, useAdmin, useRun } from '../kit';
import { SecurityCard } from './security';
import { SignInCard } from './sign-in';

/** Staff passwords: at least 12 characters (server rule). */
export const PASSWORD_MIN = 12;

/** The typed confirmation matches the chosen admin's email (case and outer spaces aside, as the server compares). */
export const transferConfirmed = (typed: string, email: string) =>
  email !== '' && typed.trim().toLowerCase() === email.toLowerCase();

/** Admins who can take the owner role: active, not invited, not me. */
export const transferTargets = (staff: Json[], me: unknown) =>
  staff.filter(
    (m) => m.role === 'admin' && m.active === true && m.invited !== true && m.id !== me && m.is_owner !== true,
  );

export default function AccountScreen() {
  const account = useAdmin(['me-account'], myAccount);
  return (
    <Screen>
      <Loaded query={account}>{(a) => <Account a={a} />}</Loaded>
    </Screen>
  );
}

function Account({ a }: { a: Json }) {
  const { t } = useT();
  const owner = a.is_owner === true;
  // The server's rank names the developer's account; it never shows the owner tag its stored row carries.
  const badge = a.rank === 'developer' ? t('cRoleDeveloper') : owner ? t('oaOwnerBadge') : null;
  return (
    <>
      <Card title={t('oaTitle')} right={badge ? <StatusPill tone="requested" label={badge} /> : null}>
        <InfoRow label={t('oaSessions')} value={str(a.active_sessions ?? '-')} />
        {!owner && a.owner_exists === true ? <Muted>{t('oaNotOwner')}</Muted> : null}
      </Card>
      <PasswordCard />
      <SecurityCard />
      <SignInCard />
      {owner ? (
        <>
          <AlertPhoneCard masked={str(a.alert_phone_masked)} />
          <SignOutAllCard />
          <TransferCard me={a.id} />
        </>
      ) : null}
    </>
  );
}

function PasswordCard() {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const save = async () => {
    if (next.length < PASSWORD_MIN) return toast(t('cWeakPassword'));
    const ok = await run(() => changePassword(api, current, next), { done: 'oaPasswordChanged' });
    // The server signs every device out; this one follows.
    if (ok !== undefined) await logout(api);
  };
  return (
    <Card title={t('oaPassword')}>
      <Muted>{t('oaPasswordNote')}</Muted>
      <LabeledField
        label={t('oaCurrentPassword')}
        value={current}
        onChangeText={setCurrent}
        secureTextEntry
        autoComplete="current-password"
        textContentType="password"
      />
      <LabeledField
        label={t('oaNewPassword')}
        hint={t('cPasswordRule')}
        value={next}
        onChangeText={setNext}
        secureTextEntry
        autoComplete="new-password"
        textContentType="newPassword"
      />
      <PrimaryButton
        compact
        label={t('oaPassword')}
        onPress={() => void save()}
        disabled={current === '' || next === ''}
        busy={busy}
      />
    </Card>
  );
}

function AlertPhoneCard({ masked }: { masked: string }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [phone, setPhone] = useState('');
  const save = async () => {
    if (!isMobile(phone)) return toast(t('cInvalidValue'));
    const ok = await run(() => setAlertPhone(api, phoneDigits(phone)), { done: 'oaPhoneSaved' });
    if (ok !== undefined) setPhone('');
  };
  return (
    <Card title={t('oaAlertPhone')}>
      <Txt>{masked || t('oaAlertPhoneNone')}</Txt>
      <Muted>{t('oaPhoneNote')}</Muted>
      <LabeledField
        label={t('oaChangePhone')}
        placeholder={t('oaPhoneHint')}
        value={phone}
        onChangeText={setPhone}
        keyboardType="phone-pad"
      />
      <SecondaryButton label={t('oaChangePhone')} onPress={() => void save()} disabled={busy || phone === ''} />
    </Card>
  );
}

function SignOutAllCard() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [ask, setAsk] = useState(false);
  const confirm = async () => {
    const ok = await run(() => signOutEverywhere(api));
    setAsk(false);
    if (ok !== undefined) await logout(api);
  };
  return (
    <Card title={t('oaSignOutAll')}>
      <Muted>{t('oaSignOutAllBody')}</Muted>
      <SecondaryButton label={t('oaSignOutAll')} onPress={() => setAsk(true)} />
      <GlassDialog
        visible={ask}
        title={t('oaSignOutAll')}
        body={t('oaSignOutAllBody')}
        confirmLabel={t('oaSignOutAll')}
        danger
        cancelLabel={t('oaCancel')}
        busy={busy}
        onCancel={() => setAsk(false)}
        onConfirm={() => void confirm()}
      />
    </Card>
  );
}

function TransferCard({ me }: { me: unknown }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const staff = useAdmin(['staff'], staffList);
  const [to, setTo] = useState('');
  const [typed, setTyped] = useState('');
  const [ask, setAsk] = useState(false);
  const targets = transferTargets(staff.data ?? [], me);
  const email = str(targets.find((m) => m.id === to)?.email);
  const confirm = async () => {
    await run(() => transferOwner(api, to, typed.trim()), { done: 'oaTransferDone' });
    setAsk(false);
  };
  return (
    <Card title={t('oaTransfer')}>
      <Muted>{t('oaTransferBody')}</Muted>
      {targets.length === 0 ? (
        <Muted>{t('oaTransferNone')}</Muted>
      ) : (
        <View style={s.gap}>
          <Txt variant="label" color={light.inkSoft}>
            {t('oaTransferTarget')}
          </Txt>
          <FilterChips
            inset={0}
            options={targets.map((m) => ({ key: str(m.id), label: `${str(m.name)} · ${str(m.email)}` }))}
            value={to}
            onChange={setTo}
          />
          <LabeledField
            label={t('oaTransferConfirm')}
            placeholder={email}
            value={typed}
            onChangeText={setTyped}
            autoCapitalize="none"
            keyboardType="email-address"
          />
          <SecondaryButton
            label={t('oaTransfer')}
            onPress={() => setAsk(true)}
            disabled={to === '' || !transferConfirmed(typed, email)}
          />
        </View>
      )}
      <GlassDialog
        visible={ask}
        title={t('oaTransfer')}
        body={t('oaTransferBody')}
        confirmLabel={t('oaContinue')}
        cancelLabel={t('oaCancel')}
        busy={busy}
        onCancel={() => setAsk(false)}
        onConfirm={() => void confirm()}
      />
    </Card>
  );
}

const s = StyleSheet.create({ gap: { gap: space.sm } });

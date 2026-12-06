import { Redirect } from 'expo-router';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { createFirstAdmin, isApiError, useApi, useSession } from '@uzipsa/api';
import { useT, type T } from '@uzipsa/i18n';
import { PrimaryButton, Txt, light, space } from '@uzipsa/ui';

import { BrandMark } from '../src/brand';
import { LabeledField } from '../src/kit';
import { LANDING } from '../src/nav';
import { PASSWORD_MIN } from '../src/screens/account';

/** Why the server refused the first owner, in words. */
export function firstRunError(t: T, error: (e: unknown) => string, e: unknown): string {
  if (!isApiError(e)) return error(e);
  if (e.status === 403) return t('cWrongSetupCode');
  if (e.status === 410) return t('cSetupCodeExpired');
  if (e.status === 400) return e.code === 'weak_password' ? t('cWeakPassword') : t('cInvalidValue');
  return error(e);
}

/** First run: the owner account, made with the setup code the install printed, then signed in (no enrolment step). */
export default function FirstRun() {
  const { t, error } = useT();
  const api = useApi();
  const { signedIn } = useSession();
  const [f, setF] = useState({ code: '', name: '', email: '', password: '' });
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  if (signedIn) return <Redirect href={`/${LANDING}`} />;

  const set = (patch: Partial<typeof f>) => setF({ ...f, ...patch });
  const ready = f.code.trim() !== '' && f.name.trim() !== '' && f.email.trim() !== '' && f.password !== '' && !busy;
  const submit = async () => {
    if (f.password.length < PASSWORD_MIN) return setFailure(t('cWeakPassword'));
    setBusy(true);
    setFailure(null);
    try {
      await createFirstAdmin(api, {
        code: f.code.trim(),
        name: f.name.trim(),
        email: f.email.trim(),
        password: f.password,
      });
    } catch (e) {
      setFailure(firstRunError(t, error, e));
      setBusy(false);
    }
  };

  return (
    <ScrollView contentContainerStyle={s.page}>
      <View style={s.card}>
        <BrandMark size={48} />
        <Txt variant="headline" accessibilityRole="header">
          {t('cFirstRunTitle')}
        </Txt>
        <Txt color={light.inkSoft}>{t('cFirstRunBody')}</Txt>
        <LabeledField
          label={t('cFirstRunCode')}
          value={f.code}
          onChangeText={(code) => set({ code })}
          autoCapitalize="none"
        />
        <LabeledField label={t('cName')} value={f.name} onChangeText={(name) => set({ name })} />
        <LabeledField
          label={t('cEmail')}
          value={f.email}
          onChangeText={(email) => set({ email })}
          keyboardType="email-address"
          autoCapitalize="none"
          autoComplete="username"
          textContentType="username"
        />
        <LabeledField
          label={t('cPassword')}
          hint={t('cPasswordRule')}
          value={f.password}
          onChangeText={(password) => set({ password })}
          secureTextEntry
          autoComplete="new-password"
          textContentType="newPassword"
        />
        {failure ? (
          <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
            {failure}
          </Txt>
        ) : null}
        <PrimaryButton label={t('cFirstRunCreate')} onPress={() => void submit()} disabled={!ready} busy={busy} />
      </View>
    </ScrollView>
  );
}

const s = StyleSheet.create({
  page: { flexGrow: 1, alignItems: 'center', justifyContent: 'center', padding: space.gutter },
  card: { width: '100%', maxWidth: 440, gap: space.md },
});

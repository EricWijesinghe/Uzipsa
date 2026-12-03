import { router, useLocalSearchParams } from 'expo-router';
import { useState, type ReactNode } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { isApiError, redeemPasswordLink, requestPasswordLink, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { PrimaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';

import { BrandMark } from '../src/brand';
import { LabeledField } from '../src/kit';
import { PASSWORD_MIN } from '../src/screens/account';

/**
 * 비밀번호 재설정 (k01a, switch password_link): the account's email, then a link by SMS to the phone on the account (the
 * server sends no mail). The link opens this page with `?token=` to set the new password. The answer is the same whether
 * the email has an account or not. While the switch is off the code reset (app/password.tsx) is the way.
 */
export default function ResetPassword() {
  const { token } = useLocalSearchParams<{ token?: string }>();
  return token ? <NewPassword token={token} /> : <AskLink />;
}

type Message = { ok: boolean; text: string } | null;

function Shell({
  title,
  body,
  children,
  message,
}: {
  title: string;
  body: string;
  children: ReactNode;
  message: Message;
}) {
  const { t } = useT();
  return (
    <ScrollView contentContainerStyle={s.page}>
      <View style={s.card}>
        <BrandMark size={48} />
        <Txt variant="headline" accessibilityRole="header">
          {title}
        </Txt>
        <Txt color={light.inkSoft}>{body}</Txt>
        {children}
        {message ? (
          <Txt
            color={message.ok ? light.brand : light.danger}
            accessibilityRole="alert"
            accessibilityLiveRegion="polite"
          >
            {message.text}
          </Txt>
        ) : null}
        <View style={s.center}>
          <TextButton label={t('pwlHaveCode')} onPress={() => router.replace('/password')} />
          <TextButton label={t('cBackToLogin')} onPress={() => router.replace('/login')} />
        </View>
      </View>
    </ScrollView>
  );
}

function AskLink() {
  const { t, error } = useT();
  const api = useApi();
  const [email, setEmail] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<Message>(null);
  const send = async () => {
    setBusy(true);
    setMessage(null);
    try {
      await requestPasswordLink(api, email.trim());
      setMessage({ ok: true, text: t('pwlSent') });
    } catch (e) {
      setMessage({ ok: false, text: isApiError(e) && e.status === 404 ? t('pwlOff') : error(e) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Shell title={t('pwlTitle')} body={t('pwlBody')} message={message}>
      <LabeledField
        label={t('cEmail')}
        value={email}
        onChangeText={setEmail}
        keyboardType="email-address"
        autoCapitalize="none"
        autoComplete="username"
        textContentType="username"
      />
      <PrimaryButton
        label={t('pwlSend')}
        onPress={() => void send()}
        disabled={!email.includes('@') || busy}
        busy={busy}
      />
    </Shell>
  );
}

function NewPassword({ token }: { token: string }) {
  const { t, error } = useT();
  const api = useApi();
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<Message>(null);
  const save = async () => {
    if (password.length < PASSWORD_MIN) return setMessage({ ok: false, text: t('cWeakPassword') });
    setBusy(true);
    setMessage(null);
    try {
      await redeemPasswordLink(api, token, password);
      setMessage({ ok: true, text: t('cPasswordSetDone') });
    } catch (e) {
      const dead = isApiError(e) && (e.code === 'link_invalid' || e.status === 404);
      setMessage({ ok: false, text: dead ? t('pwlInvalid') : error(e) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Shell title={t('pwlTitle')} body={t('pwlNewBody')} message={message}>
      <LabeledField
        label={t('oaNewPassword')}
        hint={t('cPasswordRule')}
        value={password}
        onChangeText={setPassword}
        secureTextEntry
        autoComplete="new-password"
        textContentType="newPassword"
      />
      <PrimaryButton label={t('save')} onPress={() => void save()} disabled={password === '' || busy} busy={busy} />
    </Shell>
  );
}

const s = StyleSheet.create({
  page: { flexGrow: 1, alignItems: 'center', justifyContent: 'center', padding: space.gutter },
  card: { width: '100%', maxWidth: 440, gap: space.md },
  center: { alignItems: 'center' },
});

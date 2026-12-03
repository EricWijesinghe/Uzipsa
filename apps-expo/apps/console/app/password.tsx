import { router, useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { changeTempPassword, isApiError, ownerReset, redeemStaffCode, suggestPassword, useApi } from '@uzipsa/api';
import { phoneDigits } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { PrimaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';

import { BrandMark } from '../src/brand';
import { LabeledField } from '../src/kit';
import { heldChangeToken, holdChangeToken } from '../src/pending-change';
import { PASSWORD_MIN } from '../src/screens/account';

/**
 * Setting a password with a code, linked from the login page:
 * - `?mode=owner`: the owner's reset with the one-hour code the server prints (서버 코드로 비밀번호 재설정);
 * - `?mode=change`: after a temporary-password sign-in, the account's own password (ChangePassword); `&reason=breached`
 *   when the sign-in found the password in a known breach (M10.3);
 * - otherwise: a new or reset staff member with the code from SMS (or handed over by an admin).
 */
export default function PasswordWithCode() {
  const { mode, reason } = useLocalSearchParams<{ mode?: string; reason?: string }>();
  if (mode === 'change') return <ChangePassword breached={reason === 'breached'} />;
  return <WithCode owner={mode === 'owner'} />;
}

function WithCode({ owner }: { owner: boolean }) {
  const { t, error } = useT();
  const api = useApi();
  const [who, setWho] = useState('');
  const [code, setCode] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);
  const ready = who.trim() !== '' && code.trim() !== '' && password !== '' && !busy;

  const submit = async () => {
    if (password.length < PASSWORD_MIN) return setMessage({ ok: false, text: t('cWeakPassword') });
    setBusy(true);
    setMessage(null);
    try {
      if (owner) await ownerReset(api, { email: who.trim(), code: code.trim(), new_password: password });
      else await redeemStaffCode(api, { phone: phoneDigits(who), code: code.trim(), password });
      setMessage({ ok: true, text: t('cPasswordSetDone') });
    } catch (e) {
      const wrong = isApiError(e) && (e.status === 401 || e.status === 403 || e.code === 'invalid_code');
      setMessage({ ok: false, text: wrong ? t('cCodeWrong') : error(e) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <ScrollView contentContainerStyle={s.page}>
      <View style={s.card}>
        <BrandMark size={48} />
        <Txt variant="headline" accessibilityRole="header">
          {t(owner ? 'cOwnerResetTitle' : 'cStaffCodeLink')}
        </Txt>
        <Txt color={light.inkSoft}>{t(owner ? 'cOwnerResetBody' : 'cStaffCodeRedeemBody')}</Txt>
        {owner ? (
          <LabeledField
            label={t('cEmail')}
            value={who}
            onChangeText={setWho}
            keyboardType="email-address"
            autoCapitalize="none"
            autoComplete="username"
            textContentType="username"
          />
        ) : (
          <LabeledField
            label={t('cStaffPhone')}
            value={who}
            onChangeText={setWho}
            keyboardType="phone-pad"
            autoComplete="tel"
            textContentType="telephoneNumber"
          />
        )}
        <LabeledField
          label={t(owner ? 'cServerCode' : 'cStaffCodeTitle')}
          value={code}
          onChangeText={setCode}
          autoCapitalize="none"
          autoComplete="one-time-code"
          textContentType="oneTimeCode"
        />
        <LabeledField
          label={t('oaNewPassword')}
          hint={t('cPasswordRule')}
          value={password}
          onChangeText={setPassword}
          secureTextEntry
          autoComplete="new-password"
          textContentType="newPassword"
        />
        {message ? (
          <Txt
            color={message.ok ? light.brand : light.danger}
            accessibilityRole="alert"
            accessibilityLiveRegion="polite"
          >
            {message.text}
          </Txt>
        ) : null}
        <PrimaryButton label={t('save')} onPress={() => void submit()} disabled={!ready} busy={busy} />
        <View style={s.center}>
          {owner ? null : (
            <TextButton label={t('cOwnerResetLink')} onPress={() => router.replace('/password?mode=owner')} />
          )}
          <TextButton label={t('cBackToLogin')} onPress={() => router.replace('/login')} />
        </View>
      </View>
    </ScrollView>
  );
}

/**
 * The new password after a temporary one. The change token is in memory (src/pending-change); without it (a reload)
 * the person signs in with the temporary password again. Saved, every session ends and they sign in with the new one.
 */
function ChangePassword({ breached }: { breached: boolean }) {
  const { t, error } = useT();
  const api = useApi();
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);
  const token = heldChangeToken();
  // Shown in clear only while the field still holds the suggestion, so it can be written down; typed text stays hidden.
  const [suggested, setSuggested] = useState<string | null>(null);
  const [canSuggest] = useState(() => suggestPassword() !== null);
  const suggest = () => {
    const next = suggestPassword();
    setSuggested(next);
    setPassword(next ?? '');
  };

  const submit = async () => {
    if (!token) return setMessage({ ok: false, text: t('accChangeAgain') });
    if (password.length < PASSWORD_MIN) return setMessage({ ok: false, text: t('cWeakPassword') });
    setBusy(true);
    setMessage(null);
    try {
      await changeTempPassword(api, token, password);
      holdChangeToken(null);
      setPassword('');
      setMessage({ ok: true, text: t('accChangeDone') });
    } catch (e) {
      const lost = isApiError(e, 'unauthorized');
      if (lost) holdChangeToken(null);
      setMessage({ ok: false, text: lost ? t('accChangeAgain') : error(e) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <ScrollView contentContainerStyle={s.page}>
      <View style={s.card}>
        <BrandMark size={48} />
        <Txt variant="headline" accessibilityRole="header">
          {t('accChangeTitle')}
        </Txt>
        <Txt color={light.inkSoft}>{t(!token ? 'accChangeAgain' : breached ? 'brChangeBody' : 'accChangeBody')}</Txt>
        <LabeledField
          label={t('oaNewPassword')}
          hint={t('cPasswordRule')}
          value={password}
          onChangeText={setPassword}
          secureTextEntry
          autoComplete="new-password"
          textContentType="newPassword"
        />
        {canSuggest ? (
          <View style={s.start}>
            <TextButton label={t('accSuggest')} onPress={suggest} />
          </View>
        ) : null}
        {suggested !== null && password === suggested ? (
          <Txt selectable color={light.inkSoft} accessibilityLabel={t('accSuggest')}>
            {password}
          </Txt>
        ) : null}
        {message ? (
          <Txt
            color={message.ok ? light.brand : light.danger}
            accessibilityRole="alert"
            accessibilityLiveRegion="polite"
          >
            {message.text}
          </Txt>
        ) : null}
        <PrimaryButton
          label={t('save')}
          onPress={() => void submit()}
          disabled={!token || password === '' || busy}
          busy={busy}
        />
        <View style={s.center}>
          <TextButton label={t('cBackToLogin')} onPress={() => router.replace('/login')} />
        </View>
      </View>
    </ScrollView>
  );
}

const s = StyleSheet.create({
  page: { flexGrow: 1, alignItems: 'center', justifyContent: 'center', padding: space.gutter },
  card: { width: '100%', maxWidth: 440, gap: space.md },
  center: { alignItems: 'center' },
  start: { alignSelf: 'flex-start' },
});

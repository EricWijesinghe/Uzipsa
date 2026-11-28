import { Redirect, router } from 'expo-router';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { isApiError, secureStorageReady, staffLogin, useApi, useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, Icon, PrimaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';

import { LANDING } from '../src/nav';

const ART = ['brand_confirm_check', 'svc_bathroom', 'svc_kitchen', 'svc_aircon', 'svc_sofa', 'svc_move_in'];

/** Staff sign-in (k01): email and password. Uzipsa has no second factor; sensitive actions re-ask the password. */
export default function Login() {
  const { t, brand, error } = useT();
  const api = useApi();
  const { signedIn } = useSession();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  if (signedIn) return <Redirect href={`/${LANDING}`} />;
  // Plain http on a LAN address cannot keep the session: say so instead of a sign-in that fails after the server
  // has issued tokens.
  if (!secureStorageReady()) {
    return (
      <ScrollView contentContainerStyle={s.page}>
        <View style={s.card}>
          <Txt variant="headline" accessibilityRole="header">
            {t('webInsecureTitle')}
          </Txt>
          <Txt color={light.inkSoft} accessibilityRole="alert">
            {t('webInsecureBody')}
          </Txt>
        </View>
      </ScrollView>
    );
  }

  const ready = email.trim() !== '' && password !== '' && !busy;
  const submit = async () => {
    setBusy(true);
    setFailure(null);
    try {
      await staffLogin(api, email.trim(), password);
    } catch (e) {
      setFailure(isApiError(e) && e.status === 401 ? t('cLoginFailed') : error(e));
      setBusy(false);
    }
  };

  return (
    <ScrollView contentContainerStyle={s.page}>
      <View style={s.card}>
        <View style={s.art}>
          {ART.map((id) => (
            <Icon key={id} id={id} size={40} />
          ))}
        </View>
        <Txt variant="headline" accessibilityRole="header">
          {t('consoleName', { brand })}
        </Txt>
        <Field
          value={email}
          onChangeText={setEmail}
          placeholder={t('cEmail')}
          accessibilityLabel={t('cEmail')}
          autoComplete="email"
          keyboardType="email-address"
          autoCapitalize="none"
        />
        <Field
          value={password}
          onChangeText={setPassword}
          placeholder={t('cPassword')}
          accessibilityLabel={t('cPassword')}
          autoComplete="current-password"
          secureTextEntry
          onSubmitEditing={() => (ready ? void submit() : undefined)}
        />
        {failure ? (
          <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
            {failure}
          </Txt>
        ) : null}
        <PrimaryButton label={t('cLogin')} onPress={() => void submit()} disabled={!ready} busy={busy} />
        <View style={s.links}>
          <TextButton label={t('cStaffCodeLink')} onPress={() => router.push('/password')} color={light.inkSoft} />
          <TextButton
            label={t('cOwnerResetLink')}
            onPress={() => router.push('/password?mode=owner')}
            color={light.inkSoft}
          />
        </View>
      </View>
    </ScrollView>
  );
}

const s = StyleSheet.create({
  page: { flexGrow: 1, alignItems: 'center', justifyContent: 'center', padding: space.gutter },
  card: { width: '100%', maxWidth: 400, gap: space.md },
  art: { flexDirection: 'row', gap: space.sm, marginBottom: space.sm },
  links: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', gap: space.lg },
});

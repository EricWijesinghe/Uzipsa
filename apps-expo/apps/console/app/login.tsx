import { router } from 'expo-router';
import { useEffect, useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import {
  isApiError,
  loginTotpSetup,
  passkeysSupported,
  secureStorageReady,
  staffLogin,
  staffLoginPasskey,
  staffLoginTotpEnrol,
  staffLoginVerify,
  useApi,
  useSession,
  type MfaChallenge,
  type PasswordChange,
  type TotpSetup,
} from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, PrimaryButton, SecondaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';
import { flowFade } from '@uzipsa/ui/src/glass';

import { LabeledField } from '../src/kit';
import { BrandMark } from '../src/brand';
import { CodeField, RecoveryCodes, TotpSetupForm } from '../src/mfa';
import { LANDING, isAdmin } from '../src/nav';
import { holdChangeToken } from '../src/pending-change';
import { ADMIN_BUILD } from '../src/sections/admin/build';

/**
 * The account sets its own password first (app/password.tsx): after a temporary password, or (M10.3) a password found in
 * a breach. The token is kept in memory only.
 */
const toPasswordChange = (next: PasswordChange) => {
  holdChangeToken(next.changeToken);
  router.push(next.breached ? '/password?mode=change&reason=breached' : '/password?mode=change');
};

/**
 * Staff sign-in (k01): email and password, then a second factor when the account has one (authenticator code,
 * passkey or recovery code), or a mandatory authenticator set-up when the developer requires one for admins.
 */
export default function Login() {
  const { t, brand, error } = useT();
  const api = useApi();
  const { signedIn, role } = useSession();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  const [challenge, setChallenge] = useState<MfaChallenge | null>(null);
  const [codes, setCodes] = useState<{ codes: string[]; finish: () => Promise<void> } | null>(null);
  // Set before the recovery code is sent: the session lands first, and a lost authenticator is replaced under 내 계정.
  const [recovering, setRecovering] = useState(false);
  // Signed in: home dissolves in over this screen (a view transition on the web), instead of a cut to a blank page.
  const target = recovering && isAdmin(role) ? '/account' : `/${LANDING}`;
  const leaving = signedIn && !codes;
  useEffect(() => {
    if (leaving) flowFade(() => router.replace(target as never));
  }, [leaving, target]);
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

  const restart = () => {
    setChallenge(null);
    setPassword('');
    setFailure(null);
  };

  const ready = email.trim() !== '' && password !== '' && !busy;
  const submit = async () => {
    setBusy(true);
    setFailure(null);
    try {
      const next = await staffLogin(api, email.trim(), password);
      setBusy(false);
      if (next && 'changeToken' in next) {
        setPassword('');
        toPasswordChange(next);
        return;
      }
      setChallenge(next);
    } catch (e) {
      const plain401 = isApiError(e) && e.status === 401 && e.code !== 'temp_password_expired';
      setFailure(plain401 ? t('cLoginFailed') : error(e));
      setBusy(false);
    }
  };

  // The house mark on every sign-in screen, as on 비밀번호 and 비밀번호 재설정.
  const head = (
    <>
      <BrandMark size={48} />
      <Txt variant="headline" accessibilityRole="header">
        {t('consoleName', { brand })}
      </Txt>
    </>
  );

  if (codes) {
    return (
      <ScrollView contentContainerStyle={s.page}>
        <View style={s.card}>
          {head}
          <Txt variant="title">{t('mfRecovery')}</Txt>
          <RecoveryCodes codes={codes.codes} onDone={() => void codes.finish().then(() => setCodes(null))} />
        </View>
      </ScrollView>
    );
  }

  if (challenge) {
    return (
      <ScrollView contentContainerStyle={s.page}>
        <View style={s.card}>
          {head}
          {challenge.enrol ? (
            <Enrol challenge={challenge} onCodes={setCodes} onRestart={restart} />
          ) : (
            <SecondStep challenge={challenge} onRestart={restart} onRecovering={setRecovering} />
          )}
        </View>
      </ScrollView>
    );
  }

  return (
    <ScrollView contentContainerStyle={s.page}>
      <View style={s.card}>
        {head}
        <Txt variant="small" color={light.inkMuted} style={s.sub}>
          {t('cLoginSub')}
        </Txt>
        <LabeledField
          label={t('cEmail')}
          value={email}
          onChangeText={setEmail}
          autoComplete="username"
          textContentType="username"
          keyboardType="email-address"
          autoCapitalize="none"
        />
        <LabeledField
          label={t('cPassword')}
          value={password}
          onChangeText={setPassword}
          placeholder={t('cPassword')}
          autoComplete="current-password"
          textContentType="password"
          secureTextEntry
          onSubmitEditing={() => (ready ? void submit() : undefined)}
        />
        {failure ? (
          <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
            {failure}
          </Txt>
        ) : null}
        <PrimaryButton label={t('cLogin')} onPress={() => void submit()} disabled={!ready} busy={busy} />
        {/* One way in (design k01): the code page offers the owner's server-code reset too. */}
        <View style={s.center}>
          <TextButton label={t('cForgotPassword')} onPress={() => router.push('/reset-password')} />
        </View>
      </View>
    </ScrollView>
  );
}

/** The factor: authenticator code, passkey, or one recovery code. A finished step signs in (the page redirects). */
function SecondStep({
  challenge,
  onRestart,
  onRecovering,
}: {
  challenge: MfaChallenge;
  onRestart: () => void;
  onRecovering: (on: boolean) => void;
}) {
  const { t, error } = useT();
  const api = useApi();
  const passkey = challenge.methods.includes('passkey') && passkeysSupported();
  // The desk app has no 내 계정 to replace a lost factor in, so a single-use recovery code would be spent for nothing.
  const onlyRecovery = !challenge.methods.includes('totp') && !passkey;
  const [recovery, setRecovery] = useState(ADMIN_BUILD && onlyRecovery);
  const [value, setValue] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(ADMIN_BUILD || !onlyRecovery ? null : t('err_web_only'));
  const attempt = async (action: () => Promise<PasswordChange | null>) => {
    setBusy(true);
    setFailure(null);
    try {
      const change = await action();
      if (change) {
        // The factor is proven but the password was found in a breach: a new one before the session.
        onRestart();
        toPasswordChange(change);
      }
    } catch (e) {
      // 401 here is a wrong factor or an expired sign-in step (5 minutes): both start the same way again.
      setFailure(isApiError(e, 'cancelled') ? null : isApiError(e) && e.status === 401 ? t('mfWrong') : error(e));
      setValue('');
      setBusy(false);
    }
  };
  const submit = () => {
    onRecovering(recovery);
    void attempt(() =>
      staffLoginVerify(api, challenge.mfaToken, recovery ? { recovery_code: value.trim() } : { code: value }),
    );
  };
  return (
    <>
      <Txt variant="title">{t('mfSignInTitle')}</Txt>
      <Txt color={light.inkSoft}>{t(recovery ? 'mfRecoveryBody' : 'mfSignInBody')}</Txt>
      {passkey ? (
        <PrimaryButton
          label={t('mfUsePasskey')}
          onPress={() => void attempt(() => staffLoginPasskey(api, challenge.mfaToken))}
          busy={busy}
        />
      ) : null}
      {recovery ? (
        <Field
          value={value}
          onChangeText={setValue}
          placeholder={t('mfRecovery')}
          accessibilityLabel={t('mfRecovery')}
          autoCapitalize="characters"
          autoFocus
          onSubmitEditing={() => (value.trim() ? submit() : undefined)}
        />
      ) : challenge.methods.includes('totp') ? (
        <CodeField value={value} onChange={setValue} onSubmit={submit} />
      ) : null}
      {failure ? (
        <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
          {failure}
        </Txt>
      ) : null}
      {recovery || challenge.methods.includes('totp') ? (
        <SecondaryButton
          label={t('mfConfirm')}
          onPress={submit}
          disabled={busy || (recovery ? value.trim() === '' : value.length !== 6)}
        />
      ) : null}
      <View style={s.links}>
        {challenge.methods.includes('recovery') ? (
          <TextButton
            label={t(recovery ? 'mfUseCode' : 'mfUseRecovery')}
            onPress={() => {
              setValue('');
              if (!ADMIN_BUILD) return setFailure(t('err_web_only'));
              setRecovery(!recovery);
              setFailure(null);
            }}
          />
        ) : null}
        <TextButton label={t('mfBack')} onPress={onRestart} />
      </View>
    </>
  );
}

/** Mandatory set-up: the authenticator is connected before the first session, and the recovery codes shown once. */
function Enrol({
  challenge,
  onCodes,
  onRestart,
}: {
  challenge: MfaChallenge;
  onCodes: (c: { codes: string[]; finish: () => Promise<void> }) => void;
  onRestart: () => void;
}) {
  const { t, error } = useT();
  const api = useApi();
  const [setup, setSetup] = useState<TotpSetup | null>(null);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  useEffect(() => {
    // Each call makes a new secret: only the latest answer may be shown (React runs effects twice in development).
    let live = true;
    loginTotpSetup(api, challenge.mfaToken).then(
      (next) => (live ? setSetup(next) : undefined),
      (e: unknown) => (live ? setLoadError(e) : undefined),
    );
    return () => {
      live = false;
    };
  }, [api, challenge.mfaToken]);
  const confirm = async (code: string) => {
    setBusy(true);
    setFailure(null);
    try {
      const done = await staffLoginTotpEnrol(api, challenge.mfaToken, code);
      if (done.codes.length > 0) onCodes(done);
      else await done.finish();
    } catch (e) {
      setFailure(isApiError(e) && e.status === 401 ? t('mfWrong') : error(e));
      setBusy(false);
    }
  };
  return (
    <>
      <Txt variant="title">{t('mfEnrolTitle')}</Txt>
      <Txt color={light.inkSoft}>{t('mfEnrolBody')}</Txt>
      {setup ? (
        <TotpSetupForm setup={setup} onCode={(c) => void confirm(c)} busy={busy} failure={failure} />
      ) : loadError ? (
        <Txt color={light.danger} accessibilityRole="alert">
          {error(loadError)}
        </Txt>
      ) : null}
      <View style={s.links}>
        <TextButton label={t('mfBack')} onPress={onRestart} />
      </View>
    </>
  );
}

const s = StyleSheet.create({
  page: { flexGrow: 1, alignItems: 'center', justifyContent: 'center', padding: space.gutter },
  card: { width: '100%', maxWidth: 400, gap: space.md },
  sub: { marginTop: -space.sm },
  center: { alignItems: 'center' },
  // Left, like the logo and title above; the links in the brand link colour (as in the previous console).
  links: { flexDirection: 'row', flexWrap: 'wrap', columnGap: space.lg, marginLeft: -space.sm },
});

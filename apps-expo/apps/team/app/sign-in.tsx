import { useRouter } from '../src/router';
import { useEffect, useState } from 'react';
// shortcut: React Native's KeyboardAvoidingView until keyboard-controller ships in the R2 native release (spec §10).
import { KeyboardAvoidingView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { ApiError, requestOtp, teamClaim, teamDeviceId, teamVerify, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, light, space, useToast } from '@uzipsa/ui';

import { deviceLabel } from '../src/api';
import { BigButton, FadeIn, fieldType, SoftButton, T } from '../src/kit';
import { appStore } from '../src/store';

/** While another phone holds the sign-in, ask again this often. */
export const CLAIM_POLL_MS = 10_000;

type Step = { at: 'phone' } | { at: 'code' } | { at: 'pending'; claimToken: string };

/**
 * Phone code sign-in for team leaders and workers. A phone other than the bound one waits on this screen until the
 * office or the old phone approves it (the server's claim token, polled).
 */
export default function SignIn() {
  const api = useApi();
  const router = useRouter();
  const showToast = useToast();
  const { t, error } = useT();
  const [step, setStep] = useState<Step>({ at: 'phone' });
  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    setProblem(null);
    try {
      await action();
    } catch (e) {
      setProblem(error(e));
    } finally {
      setBusy(false);
    }
  };

  const send = () =>
    run(async () => {
      const dev = await requestOtp(api, phone.trim(), 'ko'); // the code SMS stays Korean
      if (dev) setCode(dev);
      setStep({ at: 'code' });
    });

  const verify = () =>
    run(async () => {
      const device = await teamDeviceId(appStore());
      const r = await teamVerify(
        api,
        { phone: phone.trim(), code: code.trim(), deviceId: device, deviceLabel: deviceLabel() },
        appStore(),
      );
      if (r.status === 'signed_in') router.replace('/');
      else setStep({ at: 'pending', claimToken: r.claimToken });
    });

  const claimToken = step.at === 'pending' ? step.claimToken : null;
  const check = async (quiet: boolean) => {
    if (!claimToken) return;
    try {
      if (await teamClaim(api, claimToken, appStore())) router.replace('/');
      else if (!quiet) showToast(t('tmPendingStill'));
    } catch (e) {
      // Turned down, or older than a day: stop asking (leaving the step ends the timer) and say so.
      if (e instanceof ApiError && e.status === 404) {
        setStep({ at: 'phone' });
        setProblem(t('tmPendingGone'));
      } else if (!quiet) setProblem(error(e));
    }
  };

  useEffect(() => {
    if (!claimToken) return;
    const timer = setInterval(() => void check(true), CLAIM_POLL_MS);
    return () => clearInterval(timer);
    // check reads only claimToken, which is a dependency
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [claimToken]);

  return (
    <SafeAreaView style={s.screen}>
      <KeyboardAvoidingView style={s.screen} behavior="padding">
        <FadeIn key={step.at} style={s.body}>
          <T variant="headline">{t('tmAppName')}</T>
          {step.at === 'pending' ? (
            <>
              <T variant="title">{t('tmPendingTitle')}</T>
              <T color={light.inkSoft}>{t('tmPendingBody')}</T>
              <BigButton label={t('tmPendingCheck')} onPress={() => void check(false)} />
              <SoftButton plain label={t('tmStartOver')} onPress={() => setStep({ at: 'phone' })} />
            </>
          ) : (
            <>
              <T variant="title">{t('tmSignInTitle')}</T>
              <T color={light.inkSoft}>{t('tmSignInHint')}</T>
              <Field
                value={phone}
                onChangeText={setPhone}
                placeholder={t('tmPhone')}
                accessibilityLabel={t('tmPhone')}
                keyboardType="phone-pad"
                autoComplete="tel"
                textContentType="telephoneNumber"
                editable={step.at === 'phone'}
                style={fieldType('titleSmall')}
              />
              {step.at === 'code' ? (
                <Field
                  value={code}
                  onChangeText={setCode}
                  placeholder={t('tmCode')}
                  accessibilityLabel={t('tmCode')}
                  keyboardType="number-pad"
                  autoComplete="sms-otp"
                  textContentType="oneTimeCode"
                  maxLength={6}
                  style={fieldType('titleSmall')}
                />
              ) : null}
              {step.at === 'phone' ? (
                <BigButton label={t('tmSendCode')} onPress={send} busy={busy} disabled={phone.trim().length < 10} />
              ) : (
                <View style={s.stack}>
                  <BigButton label={t('tmSignIn')} onPress={verify} busy={busy} disabled={code.trim().length !== 6} />
                  <SoftButton plain label={t('tmResend')} onPress={send} disabled={busy} />
                </View>
              )}
            </>
          )}
          {problem ? (
            <FadeIn key={problem}>
              <T color={light.danger} accessibilityLiveRegion="polite">
                {problem}
              </T>
            </FadeIn>
          ) : null}
        </FadeIn>
      </KeyboardAvoidingView>
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.canvas },
  body: { padding: space.gutter, paddingTop: space.huge, gap: space.lg },
  stack: { gap: space.sm },
});

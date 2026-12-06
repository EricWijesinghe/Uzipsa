import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../src/router';
import { useEffect, useRef, useState } from 'react';
import { KeyboardAvoidingView, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import {
  consentPayload,
  requestOtp,
  requiredAgreed,
  SIGNUP_CONSENT_KINDS,
  SIGNUP_REQUIRED,
  unwrap,
  useApi,
  verifyOtp,
  type ConsentKind,
} from '@uzipsa/api';
import { formatKoreanPhone, isMobile, phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { CheckRow, Field, Hairline, MIN_TOUCH, PrimaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';

import { BackHeader } from '../src/header';
import { finishSignIn, type SignInReason } from '../src/sign-in';

const RESEND_SECONDS = 60;
/** How long a code works (server OTP_TTL_SECS): the 남은 시간 count. */
const CODE_SECONDS = 180;
const CODE_LENGTH = 6;

const REASON_TITLE: Record<SignInReason, MessageKey> = {
  generic: 'guestSheetTitle',
  quote: 'guestReasonQuote',
  book: 'guestReasonBook',
  chat: 'guestReasonChat',
  account: 'guestReasonAccount',
};

const CONSENT_TITLE: Record<ConsentKind, MessageKey> = {
  terms: 'pvTerms',
  privacy: 'pvPrivacy',
  overseas_transfer: 'pvOverseas',
  marketing: 'pvMarketing',
};

const CONSENT_NOTE: Partial<Record<ConsentKind, MessageKey>> = {
  marketing: 'signInMarketingNote',
};

/**
 * Consents asked at sign-up (c03). Version 1 has no outside chat helper, so the overseas transfer consent is not asked
 * here: it is sent as not granted and the member can still turn it on under 더보기 › 동의 관리 (app push alerts).
 */
const ASKED = SIGNUP_CONSENT_KINDS.filter((k) => k !== 'overseas_transfer');

type Step = { kind: 'phone' } | { kind: 'code'; phone: string; devCode: string | null } | { kind: 'profile' };

/**
 * Phone sign-in sheet (c03, c04): number + consents, six-digit code, then a name for a new account. The name step can
 * be closed (the account is signed in by then); 더보기 asks again (`?step=profile`).
 */
export default function SignIn() {
  const { t } = useT();
  const router = useRouter();
  const params = useLocalSearchParams<{ reason?: SignInReason; step?: string }>();
  const reason = params.reason;
  const done = useRef(false);
  const [step, setStep] = useState<Step>(params.step === 'profile' ? { kind: 'profile' } : { kind: 'phone' });
  const [granted, setGranted] = useState<Partial<Record<ConsentKind, boolean>>>({});

  // Closing the sheet any other way tells the caller the guest stayed a guest.
  useEffect(() => () => finishSignIn(done.current), []);

  const finish = () => {
    done.current = true;
    if (router.canGoBack()) router.back();
    else router.replace('/');
  };

  return (
    <SafeAreaView style={s.screen}>
      <KeyboardAvoidingView style={s.screen} behavior="padding">
        {/* Why sign-in opened (a gated action), on the first step only; opened directly, there is nothing to explain. */}
        {reason && step.kind === 'phone' ? (
          <View style={s.sheetHead}>
            <Txt variant="title">{t(REASON_TITLE[reason ?? 'generic'] ?? 'guestSheetTitle')}</Txt>
            <Txt variant="small" color={light.inkSoft}>
              {t('guestSheetBody')}
            </Txt>
          </View>
        ) : null}
        {step.kind === 'phone' ? (
          <PhoneStep
            granted={granted}
            onGrant={(k, v) => setGranted((g) => ({ ...g, [k]: v }))}
            onClose={() => (router.canGoBack() ? router.back() : router.replace('/'))}
            onSent={(phone, devCode) => setStep({ kind: 'code', phone, devCode })}
          />
        ) : step.kind === 'code' ? (
          <CodeStep
            phone={step.phone}
            devCode={step.devCode}
            consents={consentPayload(granted)}
            onBack={() => setStep({ kind: 'phone' })}
            onVerified={(isNew) => {
              done.current = true; // signed in from here on, even if the name step is closed
              if (isNew) setStep({ kind: 'profile' });
              else finish();
            }}
          />
        ) : (
          <ProfileStep onSaved={finish} />
        )}
      </KeyboardAvoidingView>
    </SafeAreaView>
  );
}

function PhoneStep({
  granted,
  onGrant,
  onSent,
  onClose,
}: {
  granted: Partial<Record<ConsentKind, boolean>>;
  onGrant: (kind: ConsentKind, value: boolean) => void;
  onSent: (phone: string, devCode: string | null) => void;
  onClose: () => void;
}) {
  const { t, error } = useT();
  const api = useApi();
  const [phone, setPhone] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  const agreed = requiredAgreed(granted);

  const send = async () => {
    setBusy(true);
    setFailure(null);
    try {
      const digits = phoneDigits(phone);
      // Server texts (the code SMS, pushes) stay Korean whatever the app language.
      onSent(digits, await requestOtp(api, digits, 'ko'));
    } catch (e) {
      setFailure(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <View style={s.closeBar}>
        <Pressable accessibilityRole="button" accessibilityLabel={t('close')} onPress={onClose} style={s.close}>
          <MaterialIcons name="close" size={24} color={light.ink} />
        </Pressable>
      </View>
      <ScrollView contentContainerStyle={s.phoneBody} keyboardShouldPersistTaps="handled">
        <View style={s.phoneHead}>
          <Txt variant="headline">{t('loginPhoneTitle')}</Txt>
          <Txt variant="small" color={light.inkSoft}>
            {t('loginPhoneBody')}
          </Txt>
        </View>
        <Field
          value={phone}
          onChangeText={(v) => setPhone(formatKoreanPhone(v))}
          placeholder={t('loginPhoneHint')}
          keyboardType="phone-pad"
          autoComplete="tel"
          textContentType="telephoneNumber"
          maxLength={13}
          accessibilityLabel={t('loginPhoneTitle')}
        />
        <Hairline />
        <View style={s.consents}>
          <CheckRow
            label={t('consentAgreeAll')}
            checked={ASKED.every((k) => granted[k] === true)}
            onChange={(v) => ASKED.forEach((k) => onGrant(k, v))}
          />
          {ASKED.map((kind) => {
            const note = CONSENT_NOTE[kind];
            return (
              <CheckRow
                key={kind}
                label={t(CONSENT_TITLE[kind])}
                note={note ? t(note) : undefined}
                tag={SIGNUP_REQUIRED.includes(kind) ? `${t('required')} ›` : t('pvOptional')}
                checked={granted[kind] === true}
                onChange={(v) => onGrant(kind, v)}
              />
            );
          })}
        </View>
        {!agreed ? (
          <Txt variant="small" color={light.inkMuted}>
            {t('sgConsentHint')}
          </Txt>
        ) : null}
        {failure ? (
          <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
            {failure}
          </Txt>
        ) : null}
      </ScrollView>
      <View style={s.footer}>
        <PrimaryButton
          label={t('loginSendCode')}
          onPress={() => void send()}
          disabled={!isMobile(phone) || !agreed}
          busy={busy}
        />
      </View>
    </>
  );
}

function CodeStep({
  phone,
  devCode,
  consents,
  onBack,
  onVerified,
}: {
  phone: string;
  devCode: string | null;
  consents: ReturnType<typeof consentPayload>;
  onBack: () => void;
  onVerified: (isNew: boolean) => void;
}) {
  const { t, error } = useT();
  const api = useApi();
  const [code, setCode] = useState(devCode ?? '');
  const [left, setLeft] = useState(CODE_SECONDS);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  // The server refuses a new code within its cooldown, so 다시 받기 waits that long after each send.
  const resendOpen = CODE_SECONDS - left >= RESEND_SECONDS;

  useEffect(() => {
    if (left <= 0) return;
    const timer = setTimeout(() => setLeft((n) => n - 1), 1000);
    return () => clearTimeout(timer);
  }, [left]);

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    setFailure(null);
    try {
      await action();
    } catch (e) {
      setFailure(error(e));
    } finally {
      setBusy(false);
    }
  };

  const verify = () => run(async () => onVerified(await verifyOtp(api, { phone, code, consents })));
  const resend = () =>
    run(async () => {
      const dev = await requestOtp(api, phone, 'ko');
      if (dev) setCode(dev);
      setLeft(CODE_SECONDS);
    });

  return (
    <>
      <BackHeader onBack={onBack} />
      <ScrollView contentContainerStyle={s.body} keyboardShouldPersistTaps="handled">
        <Txt variant="headline">{t('loginCodeTitle')}</Txt>
        <Txt color={light.inkMuted}>{t('loginCodeSentTo', { phone: formatKoreanPhone(phone) })}</Txt>
        <Field
          value={code}
          onChangeText={(v) => setCode(v.replace(/\D/g, '').slice(0, CODE_LENGTH))}
          keyboardType="number-pad"
          autoComplete="sms-otp"
          textContentType="oneTimeCode"
          maxLength={CODE_LENGTH}
          style={s.code}
          accessibilityLabel={t('loginCodeTitle')}
          onSubmitEditing={() => (code.length === CODE_LENGTH ? void verify() : undefined)}
        />
        {failure ? (
          <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
            {failure}
          </Txt>
        ) : null}
        <View style={s.between}>
          <Txt variant="small" color={light.inkMuted}>
            {left > 0 ? t('loginTimeLeft', { time: clock(left) }) : ''}
          </Txt>
          <TextButton label={t('loginResend')} onPress={() => void resend()} disabled={!resendOpen || busy} />
        </View>
      </ScrollView>
      <View style={s.footer}>
        <PrimaryButton
          label={t('loginVerify')}
          onPress={() => void verify()}
          disabled={code.length !== CODE_LENGTH}
          busy={busy}
        />
      </View>
    </>
  );
}

function ProfileStep({ onSaved }: { onSaved: () => void }) {
  const { t, error } = useT();
  const api = useApi();
  const queryClient = useQueryClient();
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  const save = async () => {
    setBusy(true);
    setFailure(null);
    try {
      await unwrap(api.client.PATCH('/v1/me', { body: { name: name.trim(), locale: 'ko' } }));
      void queryClient.invalidateQueries({ queryKey: ['me'] });
      void queryClient.invalidateQueries({ queryKey: ['coupons'] }); // the server issues the welcome pack with the first name
      onSaved();
    } catch (e) {
      setFailure(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <ScrollView contentContainerStyle={s.body} keyboardShouldPersistTaps="handled">
        <Txt variant="headline">{t('profileTitle')}</Txt>
        <Field
          value={name}
          onChangeText={setName}
          placeholder={t('profileNameHint')}
          autoComplete="name"
          textContentType="name"
          maxLength={40}
          accessibilityLabel={t('profileNameHint')}
        />
        {failure ? (
          <Txt color={light.danger} accessibilityRole="alert" accessibilityLiveRegion="polite">
            {failure}
          </Txt>
        ) : null}
      </ScrollView>
      <View style={s.footer}>
        <PrimaryButton label={t('profileDone')} onPress={() => void save()} disabled={name.trim() === ''} busy={busy} />
      </View>
    </>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  sheetHead: {
    paddingHorizontal: space.gutter,
    paddingTop: space.xl,
    paddingBottom: space.lg,
    gap: space.xs,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  body: { padding: space.gutter, gap: space.lg },
  closeBar: { minHeight: 56, flexDirection: 'row', alignItems: 'center', paddingHorizontal: space.sm },
  close: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  phoneBody: { paddingHorizontal: space.gutter, paddingTop: space.xs, paddingBottom: space.gutter, gap: space.lg },
  phoneHead: { gap: space.sm },
  consents: { gap: space.xs },
  footer: { padding: space.gutter },
  code: { fontSize: 26, letterSpacing: 8, textAlign: 'center', fontWeight: '700' },
  between: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
});

/** 2:41 */
const clock = (seconds: number) => `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;

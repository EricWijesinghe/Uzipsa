// 설정 (V1): business profile with the logo and the fill colour (label colour picked automatically), the Toss
// Payments card and the other V1 integration cards, payment methods, and the store review account.
// Owner-gated saves (payment card, review account, unlock) ask for the password again through the step-up dialog.

import { Image } from 'expo-image';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminPaymentMethods,
  adminSetup,
  deleteReviewAccount,
  isApiError,
  putPaymentMethods,
  putReviewAccount,
  saveBusiness,
  upload,
  useApi,
  type Json,
} from '@uzipsa/api';
import { formatKoreanPhone, phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import {
  PrimaryButton,
  SecondaryButton,
  TEXT_CONTRAST,
  TextButton,
  Txt,
  contrast,
  light,
  radii,
  readableOn,
  space,
  useToast,
} from '@uzipsa/ui';

import { pickFile } from '../files';
import {
  Card,
  dayStamp,
  LabeledField,
  Loaded,
  Muted,
  Screen,
  str,
  ToggleRow,
  useAdmin,
  useDevLock,
  useRun,
} from '../kit';
import { IntegrationCard, V1_CARDS } from './integration-card';

export { integrationBody, SETUP_RESULTS, tossFormatError } from './integration-card';

export default function SettingsScreen() {
  const setup = useAdmin(['setup'], adminSetup);
  return (
    <Screen>
      <Loaded query={setup}>{(d) => <Settings d={d} />}</Loaded>
    </Screen>
  );
}

function Settings({ d }: { d: Json }) {
  const { t } = useT();
  const cards = ((d.integrations ?? []) as Json[]).filter((c) => V1_CARDS.includes(str(c.code)));
  return (
    <>
      {d.dev_mode === true ? <Txt color={light.danger}>{t('cSetupDevMode')}</Txt> : null}
      <BusinessCard business={(d.business ?? {}) as Json} />
      {cards.map((c) => (
        <IntegrationCard
          key={str(c.code)}
          card={c}
          webhook={c.code === 'tosspayments' ? str(d.toss_payments_webhook_url) : ''}
        />
      ))}
      <PayMethodsCard />
      <ReviewCard account={(d.review_account ?? null) as Json | null} />
    </>
  );
}

// ---- 사업장 정보 ----

export const BUSINESS_FIELDS: [string, MessageKey][] = [
  ['name', 'cSetupBusinessName'],
  ['name_en', 'cRbNameEn'],
  ['short_name', 'cRbShortName'],
  ['tagline', 'cRbTagline'],
  ['tagline_en', 'cRbTaglineEn'],
  ['support_phone', 'cSetupSupportPhone'],
  ['support_email', 'cSetupSupportEmail'],
  ['support_hours', 'cSetupSupportHours'],
  ['app_store_url', 'cSetupAppStoreUrl'],
  ['play_store_url', 'cSetupPlayStoreUrl'],
];

/** Store links: where the forced-update button sends people, so only the developer changes them (as the server does). */
export const DEV_ONLY_FIELDS = new Set(['app_store_url', 'play_store_url']);

export const COMPANY_FIELDS: [string, MessageKey][] = [
  ['legal_name', 'cSetupLegalName'],
  ['ceo', 'cSetupCeo'],
  ['registration_no', 'cSetupRegNo'],
  ['mail_order_no', 'cSetupMailOrderNo'],
  ['address', 'cSetupAddress'],
  ['hosting_provider', 'cSetupHostingProvider'],
  ['privacy_officer', 'cSetupPrivacyOfficer'],
  ['privacy_email', 'cRbPrivacyEmail'],
];

export const DEFAULT_FILL = '#2F6BE3';
export const isHexColor = (v: string) => /^#[0-9a-fA-F]{6}$/.test(v.trim());

/** 대표색 is drawn as text on white: warn when it does not reach normal-text contrast (the Flutter apps then ignore it). */
export const brandTextHard = (c: string) => isHexColor(c) && contrast(c.trim(), light.surface) < TEXT_CONTRAST;
/** 버튼 채움 gets an automatic label colour: warn only when neither label colour reads on it. */
export const fillLabelHard = (c: string) => isHexColor(c) && contrast(c.trim(), readableOn(c.trim())) < TEXT_CONTRAST;

export interface BusinessForm {
  top: Record<string, string>;
  company: Record<string, string>;
  color: string;
  /** 버튼 채움; empty fills with the 대표색, as before the two were split. */
  fill: string;
  logo: string | null;
  minVersion: string;
  latestVersion: string;
}

export function businessForm(b: Json): BusinessForm {
  const company = (b.company ?? {}) as Json;
  const customer = (((b.app_versions ?? {}) as Json).customer ?? {}) as Json;
  return {
    top: Object.fromEntries(BUSINESS_FIELDS.map(([k]) => [k, str(b[k])])),
    company: Object.fromEntries(COMPANY_FIELDS.map(([k]) => [k, str(company[k])])),
    color: str(b.primary_color) || DEFAULT_FILL,
    fill: str(b.fill_color),
    logo: typeof b.logo_url === 'string' ? b.logo_url : null,
    minVersion: str(customer.min_app_version),
    latestVersion: str(customer.latest_app_version),
  };
}

/** PUT body: the saved business with the form over it; fields the form does not show (links, SEO, partner app) kept. */
export function businessBody(b: Json, f: BusinessForm): Json | null {
  if (f.top.name?.trim() === '' || !isHexColor(f.color)) return null;
  if (f.fill.trim() !== '' && !isHexColor(f.fill)) return null;
  const versions = (b.app_versions ?? {}) as Json;
  return {
    ...b,
    ...f.top,
    company: { ...((b.company ?? {}) as Json), ...f.company },
    primary_color: f.color.trim().toUpperCase(),
    // Empty clears it on the server: the apps and the website then fill with the 대표색.
    fill_color: f.fill.trim().toUpperCase(),
    logo_url: f.logo,
    app_versions: {
      ...versions,
      customer: { min_app_version: f.minVersion.trim(), latest_app_version: f.latestVersion.trim() },
    },
  };
}

function BusinessCard({ business }: { business: Json }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [f, setF] = useState(() => businessForm(business));
  const [uploading, setUploading] = useState(false);
  // The update floor forces every installed app to update: the developer's, like the store links and site verification.
  const devLock = useDevLock();
  const color = isHexColor(f.color) ? f.color.trim() : DEFAULT_FILL;
  const fill = isHexColor(f.fill) ? f.fill.trim() : color;
  const pickLogo = async () => {
    const file = await pickFile('image/png,image/jpeg');
    setUploading(true);
    const url = await run(() => upload(api, file, file.name));
    setUploading(false);
    if (url) setF({ ...f, logo: url });
  };
  const save = () => {
    const body = businessBody(business, f);
    if (!body) return toast(t('cInvalidValue'));
    void run(() => saveBusiness(api, body), { done: 'cSetupSaved' });
  };
  const field = (k: string, label: MessageKey, group: 'top' | 'company') => {
    const locked = devLock && DEV_ONLY_FIELDS.has(k);
    return (
      <LabeledField
        key={`${group}.${k}`}
        label={t(label)}
        value={f[group][k] ?? ''}
        onChangeText={(v) => setF({ ...f, [group]: { ...f[group], [k]: v } })}
        editable={!locked}
        hint={locked ? t('cDevOnly') : undefined}
      />
    );
  };
  return (
    <Card title={t('cSetupBusiness')}>
      <View style={s.logoRow}>
        {f.logo ? (
          <Image source={{ uri: f.logo }} style={s.logo} contentFit="contain" accessibilityLabel={t('cSetupLogo')} />
        ) : (
          <Muted>{t('cRbNoLogoWarn')}</Muted>
        )}
        <SecondaryButton
          label={t(uploading ? 'cImageUploading' : 'cSetupLogo')}
          onPress={() => void pickLogo()}
          disabled={uploading}
        />
      </View>
      {BUSINESS_FIELDS.map(([k, label]) => field(k, label, 'top'))}
      <LabeledField
        label={t('cSetupColor')}
        hint={t('cSetupColorHint')}
        value={f.color}
        onChangeText={(c) => setF({ ...f, color: c })}
        autoCapitalize="none"
        maxLength={7}
      />
      {brandTextHard(f.color) ? <Txt color={light.danger}>{t('cSetupColorTextHard')}</Txt> : null}
      <LabeledField
        label={t('cSetupFill')}
        hint={t('cSetupFillHint')}
        value={f.fill}
        onChangeText={(c) => setF({ ...f, fill: c })}
        placeholder={color}
        autoCapitalize="none"
        maxLength={7}
      />
      {fillLabelHard(f.fill) ? <Txt color={light.danger}>{t('cSetupFillHard')}</Txt> : null}
      <View style={s.preview}>
        <Txt variant="label" color={light.inkSoft}>
          {t('cSetupColorPreview')}
        </Txt>
        <Txt variant="label" color={color} style={s.linkSample}>
          {t('cSetupColorLinkSample')}
        </Txt>
        {/* A sample, not a button: no press role, drawn smaller than the real buttons. */}
        <View style={[s.swatch, { backgroundColor: fill }]} accessible={false}>
          <Txt variant="label" color={readableOn(fill)}>
            {t('cSetupColorSample')}
          </Txt>
        </View>
      </View>
      <Txt variant="label" color={light.inkSoft}>
        {t('cSetupCompany')}
      </Txt>
      {COMPANY_FIELDS.map(([k, label]) => field(k, label, 'company'))}
      <Txt variant="label" color={light.inkSoft}>
        {t('uAppVersionTitle')}
      </Txt>
      <Muted>{t('uAppVersionHint')}</Muted>
      <LabeledField
        label={t('uMinVersion')}
        value={f.minVersion}
        onChangeText={(minVersion) => setF({ ...f, minVersion })}
        placeholder="2.0.0"
        editable={!devLock}
        hint={devLock ? t('cDevOnly') : undefined}
      />
      <LabeledField
        label={t('uLatestVersion')}
        value={f.latestVersion}
        onChangeText={(latestVersion) => setF({ ...f, latestVersion })}
        placeholder="2.0.0"
      />
      <View style={s.buttons}>
        <PrimaryButton compact label={t('cSetupSave')} onPress={save} busy={busy} disabled={uploading} />
      </View>
    </Card>
  );
}

// ---- 결제 수단 ----

/** Methods V1 does not offer: saved cards (no billing contract), identity checks and cash receipts. */
export const HIDDEN_METHODS = new Set(['card_billing', 'identity', 'cash_receipt']);
export const METHOD_LABELS: Record<string, MessageKey> = {
  card: 'apMethodCard',
  kakaopay: 'apMethodKakao',
  naverpay: 'apMethodNaver',
  tosspay: 'apMethodToss',
  virtual_account: 'apMethodVirtual',
  payco: 'apMethodPayco',
  samsungpay: 'apMethodSamsung',
  applepay: 'apMethodApple',
  transfer: 'apMethodTransfer',
  phone: 'apMethodPhone',
};

/** Enabled codes after switching one, hidden ones included as they were. */
export const enabledAfter = (rows: Json[], code: string, on: boolean) =>
  rows.filter((m) => (m.code === code ? on : m.enabled === true)).map((m) => str(m.code));

function PayMethodsCard() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const methods = useAdmin(['payment-methods'], adminPaymentMethods);
  return (
    <Card title={t('cSetupPayMethods')}>
      <Muted>{t('cSetupPayMethodsHint')}</Muted>
      <Loaded query={methods}>
        {(data) => {
          const rows = (Array.isArray(data) ? data : (((data as Json).items as Json[] | undefined) ?? [])) as Json[];
          return (
            <>
              {rows
                .filter((m) => !HIDDEN_METHODS.has(str(m.code)))
                .map((m) => (
                  <ToggleRow
                    key={str(m.code)}
                    label={METHOD_LABELS[str(m.code)] ? t(METHOD_LABELS[str(m.code)] as MessageKey) : str(m.code)}
                    hint={m.configured === false ? t('cPayMethodNoKey') : undefined}
                    value={m.enabled === true}
                    disabled={busy}
                    onChange={(on) =>
                      void run(() => putPaymentMethods(api, { enabled: enabledAfter(rows, str(m.code), on) }), {
                        done: 'cSetupSaved',
                      })
                    }
                  />
                ))}
            </>
          );
        }}
      </Loaded>
    </Card>
  );
}

// ---- 스토어 심사용 데모 계정 ----

function ReviewCard({ account }: { account: Json | null }) {
  const { t, lang } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const save = () => {
    if (!/^\d{6}$/.test(code) || phoneDigits(phone).length < 9) return toast(t('cInvalidValue'));
    void run(() => putReviewAccount(api, { phone: phoneDigits(phone), code }), {
      done: 'cSetupSaved',
      failure: (e) => (isApiError(e, 'phone_in_use') ? t('cReviewPhoneInUse') : null),
    });
  };
  return (
    <Card title={t('cReviewTitle')}>
      <Muted>{t('cReviewHint')}</Muted>
      {account?.expires_at ? (
        <Txt>{`${formatKoreanPhone(str(account.phone))} · ${t('cReviewActiveUntil', { date: dayStamp(str(account.expires_at), lang === 'en' ? 'en' : 'ko') })}`}</Txt>
      ) : null}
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
        {account ? (
          <TextButton
            label={t('cSetupClear')}
            color={light.danger}
            onPress={() => void run(() => deleteReviewAccount(api), { done: 'cSetupSaved' })}
          />
        ) : null}
      </View>
    </Card>
  );
}

const s = StyleSheet.create({
  logoRow: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  logo: { width: 64, height: 64, borderRadius: radii.chip, backgroundColor: light.surfaceHigh },
  preview: { gap: space.xs, alignItems: 'flex-start' },
  linkSample: { textDecorationLine: 'underline' },
  swatch: {
    minHeight: 36,
    paddingHorizontal: space.lg,
    borderRadius: radii.input,
    alignItems: 'center',
    justifyContent: 'center',
  },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
});

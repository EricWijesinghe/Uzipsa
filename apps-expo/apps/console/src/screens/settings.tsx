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
  disconnectIntegration,
  isApiError,
  lockIntegration,
  putPaymentMethods,
  putReviewAccount,
  saveBusiness,
  saveIntegration,
  testIntegration,
  unlockIntegration,
  upload,
  useApi,
  type Json,
} from '@uzipsa/api';
import { phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import {
  PrimaryButton,
  SecondaryButton,
  StatusPill,
  TextButton,
  Txt,
  light,
  radii,
  readableOn,
  space,
  useToast,
} from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { pickFile } from '../files';
import { Card, LabeledField, Loaded, Muted, Screen, str, ToggleRow, useAdmin, useDevLock, useRun } from '../kit';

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

export const DEFAULT_FILL = '#00BCD4';
export const isHexColor = (v: string) => /^#[0-9a-fA-F]{6}$/.test(v.trim());

export interface BusinessForm {
  top: Record<string, string>;
  company: Record<string, string>;
  color: string;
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
    logo: typeof b.logo_url === 'string' ? b.logo_url : null,
    minVersion: str(customer.min_app_version),
    latestVersion: str(customer.latest_app_version),
  };
}

/** PUT body: the saved business with the form over it; fields the form does not show (links, SEO, partner app) kept. */
export function businessBody(b: Json, f: BusinessForm): Json | null {
  if (f.top.name?.trim() === '' || !isHexColor(f.color)) return null;
  const versions = (b.app_versions ?? {}) as Json;
  return {
    ...b,
    ...f.top,
    company: { ...((b.company ?? {}) as Json), ...f.company },
    primary_color: f.color.trim().toUpperCase(),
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
      <View style={s.preview}>
        <Txt variant="label" color={light.inkSoft}>
          {t('cSetupColorPreview')}
        </Txt>
        {/* A sample, not a button: no press role, drawn smaller than the real buttons. */}
        <View style={[s.swatch, { backgroundColor: color }]} accessible={false}>
          <Txt variant="label" color={readableOn(color)}>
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

// ---- integration cards ----

/** V1 cards: payments by Toss only (no PortOne, no partner payouts), SMS, push, address search, backup. */
export const V1_CARDS = ['tosspayments', 'solapi', 'push', 'juso', 'backup'];
/** Saved cards need a Toss billing contract DODA does not have: their keys stay hidden. */
export const HIDDEN_FIELDS = new Set(['billing_client_key', 'billing_secret_key']);

const CARD_TITLES: Record<string, MessageKey> = {
  tosspayments: 'cIntTossPayments',
  solapi: 'cIntSolapi',
  push: 'cIntPush',
  juso: 'cIntJuso',
  backup: 'cIntBackup',
  // M4.2: the call desk cards, shown on the 키폰·050 screen.
  delphicom: 'cdCardDelphicom',
  centrex: 'cdCardCentrex',
  cleanus_bridge: 'cdCardCleanus',
};

interface CardField {
  name: string;
  kind: string;
  required?: boolean;
  set?: boolean;
  preview?: unknown;
}

/** Only what was typed or switched: saved secrets never come back, so an empty box keeps the stored value. */
export function integrationBody(texts: Record<string, string>, toggles: Record<string, boolean>): Json {
  const out: Json = {};
  for (const [k, v] of Object.entries(texts)) if (v.trim() !== '') out[k] = v.trim();
  for (const [k, v] of Object.entries(toggles)) out[k] = v;
  return out;
}

/** Toss keys checked before sending, as the server would (client `*_ck_`, secret `*_sk_`, 64-hex security key). */
export function tossFormatError(field: string, value: string): string | null {
  const v = value.trim();
  if (v === '') return null;
  if (field === 'client_key') return /^(test|live)_ck_\S+$/.test(v) ? null : 'invalid_client_key';
  if (field === 'secret_key') return /^(test|live)_sk_\S+$/.test(v) ? null : 'invalid_secret_key';
  if (field === 'security_key') return /^[0-9a-fA-F]{64}$/.test(v) ? null : 'invalid_security_key';
  return null;
}

/** Wording of a test result code. */
export const SETUP_RESULTS: Record<string, MessageKey> = {
  connected: 'cSetupConnected',
  sandbox_connected: 'cSetupConnected',
  live_connected: 'cSetupConnected',
  invalid_key: 'cSetupInvalidKey',
  unreachable: 'cSetupUnreachable',
  provider_error: 'cSetupUnreachable',
  not_configured: 'cSetupNotConnected',
  ip_not_allowed: 'cSetupSmsIpNotAllowed',
  sender_not_registered: 'cSetupSmsSenderMissing',
  sender_pending: 'cSetupSmsSenderPending',
  sender_unusable: 'cSetupSmsSenderUnusable',
  sender_check_failed: 'cSetupSmsSenderCheckFailed',
  low_balance: 'cSetupSmsLowBalance',
};

/** What the Solapi test found: the server IP for the allow-list, the balance, Solapi's own words, failed texts to resend. */
function SmsCheckDetail({ r, onRetry, busy }: { r: Json; onRetry: () => void; busy: boolean }) {
  const { t, won } = useT();
  const last = (r.last_send_error ?? null) as Json | null;
  const dead = Number(r.dead_letters ?? 0);
  const ipCause = r.code === 'ip_not_allowed' || r.hint === 'ip_not_allowed';
  const reason = !last
    ? ''
    : last.message
      ? str(last.message)
      : last.code === 'unreachable'
        ? t('cSetupUnreachable')
        : t('cSetupSmsProviderCode', { code: str(last.code) });
  return (
    <View style={s.preview}>
      {r.hint === 'ip_not_allowed' ? <Txt color={light.danger}>{t('cSetupSmsIpHint')}</Txt> : null}
      {r.egress_ip ? (
        <Txt selectable>{t('cSetupSmsEgressIp', { ip: str(r.egress_ip) })}</Txt>
      ) : ipCause ? (
        <Muted>{t('cSetupSmsEgressIpUnknown')}</Muted>
      ) : null}
      {typeof r.balance === 'number' ? <Muted>{t('cSetupSmsBalance', { amount: won(r.balance) })}</Muted> : null}
      {r.provider_message ? <Muted>{t('cSetupSmsProviderSays', { message: str(r.provider_message) })}</Muted> : null}
      {last ? <Txt color={light.danger}>{t('cSetupSmsLastFail', { reason })}</Txt> : null}
      {dead > 0 ? (
        <>
          <Muted>{t('cSetupSmsDeadLetters', { count: dead })}</Muted>
          <SecondaryButton label={t('cSetupSmsRetry')} onPress={onRetry} disabled={busy || r.ok !== true} />
        </>
      ) : null}
    </View>
  );
}

export function IntegrationCard({ card, webhook }: { card: Json; webhook: string }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const code = str(card.code);
  const fields = ((card.fields ?? []) as CardField[]).filter((f) => !HIDDEN_FIELDS.has(f.name));
  const [texts, setTexts] = useState<Record<string, string>>({});
  const [toggles, setToggles] = useState<Record<string, boolean>>({});
  const [result, setResult] = useState<Json | null>(null);
  const [ask, setAsk] = useState(false);
  const configured = card.configured === true;
  // Keys are the developer's: every other admin sees the card read-only.
  const devLock = useDevLock();
  const locked = card.locked === true || devLock;
  const unlocked = card.unlock_expires_at != null;
  const failure = (e: unknown) =>
    isApiError(e, 'card_locked') ? t('cSetupLocked') : isApiError(e, 'forbidden') ? t('cSetupOwnerOnly') : null;

  const save = async () => {
    const bad =
      code === 'tosspayments'
        ? Object.entries(texts)
            .map(([k, v]) => tossFormatError(k, v))
            .find(Boolean)
        : null;
    if (bad) return toast(error({ code: bad }));
    const ok = await run(() => saveIntegration(api, code, integrationBody(texts, toggles)), {
      done: 'cSetupSaved',
      failure,
    });
    if (ok !== undefined) {
      setTexts({});
      setResult(null);
    }
  };
  const test = async () => {
    const r = await run(() => testIntegration(api, code));
    if (r) setResult(r);
  };
  const retry = async () => {
    const r = await run(() => testIntegration(api, code, { retry_dead_letters: true }));
    if (r) setResult(r);
    if (r && typeof r.retried === 'number' && r.retried > 0) toast(t('cSetupSmsRetried', { count: r.retried }));
  };
  const status = !configured
    ? { tone: 'cancelled' as const, label: t('cSetupNotConnected') }
    : card.locked === true
      ? { tone: 'done' as const, label: t('cSetupLockedBadge') }
      : unlocked
        ? { tone: 'consult' as const, label: t('cSetupUnlockedBadge') }
        : card.source === 'env'
          ? { tone: 'requested' as const, label: t('cSetupFromEnv') }
          : { tone: 'paid' as const, label: t('cSetupConnected') };

  return (
    <Card title={t(CARD_TITLES[code] ?? 'cSetupTitle')} right={<StatusPill tone={status.tone} label={status.label} />}>
      {card.mode ? <Muted>{t(card.mode === 'live' ? 'cSetupModeLive' : 'cSetupModeTest')}</Muted> : null}
      {webhook ? (
        <View>
          <Txt variant="label" color={light.inkSoft}>
            {t('cSetupTossWebhook')}
          </Txt>
          <Txt selectable>{webhook}</Txt>
        </View>
      ) : null}
      {fields.map((f) =>
        f.kind === 'toggle' ? (
          <ToggleRow
            key={f.name}
            label={fieldLabel(t, f)}
            value={toggles[f.name] ?? f.preview === true}
            onChange={(v) => setToggles({ ...toggles, [f.name]: v })}
            disabled={locked}
          />
        ) : f.kind === 'map' ? (
          <Muted
            key={f.name}
          >{`${fieldLabel(t, f)} · ${f.set ? t('cSetupConnected') : t('cSetupNotConnected')}`}</Muted>
        ) : (
          <LabeledField
            key={f.name}
            label={fieldLabel(t, f)}
            value={texts[f.name] ?? ''}
            onChangeText={(v) => setTexts({ ...texts, [f.name]: v })}
            placeholder={f.set ? `${str(f.preview)} · ${t('cSetupKeepValue')}` : ''}
            secureTextEntry={f.kind === 'secret'}
            multiline={f.kind === 'file'}
            autoCapitalize="none"
            editable={!locked}
          />
        ),
      )}
      {devLock ? <Muted>{t('cDevOnly')}</Muted> : card.locked === true ? <Muted>{t('cSetupLocked')}</Muted> : null}
      {result ? (
        <Txt color={result.ok ? light.brand : light.danger} accessibilityLiveRegion="polite">
          {result.ok
            ? t('cSetupConnected')
            : t(SETUP_RESULTS[str(result.code)] ?? 'cInvalidValue', { status: str(result.sender_status) })}
        </Txt>
      ) : null}
      {result && code === 'solapi' ? <SmsCheckDetail r={result} onRetry={() => void retry()} busy={busy} /> : null}
      <View style={s.buttons}>
        {devLock ? null : (
          <PrimaryButton compact label={t('cSetupSave')} onPress={() => void save()} busy={busy} disabled={locked} />
        )}
        {configured && card.can_test !== false && !devLock ? (
          <SecondaryButton label={t('cSetupTest')} onPress={() => void test()} disabled={busy} />
        ) : null}
        {card.locked === true && !devLock ? (
          <SecondaryButton
            label={t('cSetupUnlock')}
            onPress={() => void run(() => unlockIntegration(api, code), { failure })}
            disabled={busy}
          />
        ) : null}
        {unlocked ? (
          <TextButton label={t('cSetupLockNow')} onPress={() => void run(() => lockIntegration(api, code))} />
        ) : null}
        {configured && card.source === 'console' && !devLock ? (
          <TextButton label={t('cSetupClear')} color={light.danger} onPress={() => setAsk(true)} />
        ) : null}
      </View>
      <GlassDialog
        visible={ask}
        title={t('cSetupClear')}
        body={t(CARD_TITLES[code] ?? 'cSetupTitle')}
        confirmLabel={t('cSetupClear')}
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setAsk(false)}
        onConfirm={() => void run(() => disconnectIntegration(api, code), { failure }).then(() => setAsk(false))}
      />
    </Card>
  );
}

function fieldLabel(t: ReturnType<typeof useT>['t'], f: CardField): string {
  const key = `setupField_${f.name}`;
  const label = t(key as MessageKey);
  const name = label === key ? f.name : label;
  // A middle dot, not brackets: several field names already end in their own (…).
  return f.required ? name : `${name} · ${t('cSetupOptional')}`;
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
        <Txt>{`${str(account.phone)} · ${t('cReviewActiveUntil', { date: new Date(str(account.expires_at)).toLocaleDateString(lang === 'ko' ? 'ko-KR' : 'en-US') })}`}</Txt>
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
  swatch: {
    minHeight: 36,
    paddingHorizontal: space.lg,
    borderRadius: radii.input,
    alignItems: 'center',
    justifyContent: 'center',
  },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
});

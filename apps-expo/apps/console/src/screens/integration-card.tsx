// The integration cards (keys, test, lock, clear) shared by 설정 and 키폰·050. Its own module so 키폰·050, an admin
// screen too, does not import another admin screen (test/variants.test.ts).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  disconnectIntegration,
  isApiError,
  lockIntegration,
  saveIntegration,
  testIntegration,
  unlockIntegration,
  useApi,
  type Json,
} from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { PrimaryButton, SecondaryButton, StatusPill, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Muted, str, ToggleRow, useDevLock, useRun } from '../kit';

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

/**
 * The Toss card's save body. Typed keys of the other mode (test -> live) also clear the hidden billing keys: saved
 * with the old mode they cannot work beside the new keys, and the console never shows them.
 */
export function tossBody(body: Json, card: Json): Json {
  const typed = typeof body.secret_key === 'string' ? body.secret_key : '';
  const mode = typed.startsWith('live_') ? 'live' : typed.startsWith('test_') ? 'test' : null;
  if (!mode || mode === card.mode) return body;
  const out: Json = { ...body };
  for (const f of (card.fields ?? []) as CardField[]) if (HIDDEN_FIELDS.has(f.name) && f.set) out[f.name] = null;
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
  missing_permission: 'cSetupSmsMissingPermission',
  sender_not_registered: 'cSetupSmsSenderMissing',
  sender_pending: 'cSetupSmsSenderPending',
  sender_unusable: 'cSetupSmsSenderUnusable',
  sender_check_failed: 'cSetupSmsSenderCheckFailed',
  low_balance: 'cSetupSmsLowBalance',
};

/** What a missing Solapi permission leaves unchecked, shown above the permission to add. */
const SCOPE_EFFECT: Record<string, MessageKey> = {
  'cash:read': 'cSetupSmsBalanceHidden',
  'senderid:read': 'cSetupSmsSenderUnchecked',
};

/**
 * What the Solapi test found: the server IP for the allow-list, the balance, permissions the key lacks but the check
 * passes without, Solapi's own words, failed texts to resend.
 */
function SmsCheckDetail({ r, onRetry, busy }: { r: Json; onRetry: () => void; busy: boolean }) {
  const { t, won } = useT();
  const last = (r.last_send_error ?? null) as Json | null;
  const dead = Number(r.dead_letters ?? 0);
  const warnings = (Array.isArray(r.warnings) ? r.warnings : []) as Json[];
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
      {warnings.map((w) => {
        const effect = SCOPE_EFFECT[str(w.scope)];
        return (
          <View key={str(w.scope)}>
            {effect ? <Muted>{t(effect)}</Muted> : null}
            <Muted>{t('cSetupSmsMissingPermission', { scope: str(w.scope) })}</Muted>
          </View>
        );
      })}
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
  // A refused save stays on the card until the next try, not only in a toast.
  const [saveError, setSaveError] = useState<string | null>(null);
  // What the save answered (the new mode) shows at once, before the card list reloads.
  // Kept only while the card still shows the mode it was saved over.
  const [saved, setSaved] = useState<{ mode: unknown; over: unknown } | null>(null);
  const mode = saved && saved.over === card.mode ? saved.mode : card.mode;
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
    if (bad) {
      const message = error({ code: bad });
      setSaveError(message);
      return toast(message);
    }
    setSaveError(null);
    const body = integrationBody(texts, toggles);
    const ok = await run(() => saveIntegration(api, code, code === 'tosspayments' ? tossBody(body, card) : body), {
      done: 'cSetupSaved',
      failure: (e) => {
        const message = failure(e) ?? error(e);
        setSaveError(message);
        return message;
      },
    });
    if (ok !== undefined) {
      setTexts({});
      setResult(null);
      if (ok && typeof ok === 'object' && 'mode' in ok) setSaved({ mode: (ok as Json).mode ?? null, over: card.mode });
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
      {mode ? <Muted>{t(mode === 'live' ? 'cSetupModeLive' : 'cSetupModeTest')}</Muted> : null}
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
            editable={!devLock}
          />
        ),
      )}
      {devLock ? <Muted>{t('cDevOnly')}</Muted> : card.locked === true ? <Muted>{t('cSetupLocked')}</Muted> : null}
      {result ? (
        <Txt color={result.ok ? light.brand : light.danger} accessibilityLiveRegion="polite">
          {result.ok
            ? t('cSetupConnected')
            : t(SETUP_RESULTS[str(result.code)] ?? 'cInvalidValue', {
                status: str(result.sender_status),
                scope: str(result.scope),
              })}
        </Txt>
      ) : null}
      {saveError ? (
        <Txt color={light.danger} accessibilityLiveRegion="polite">
          {saveError}
        </Txt>
      ) : null}
      {result && code === 'solapi' ? <SmsCheckDetail r={result} onRetry={() => void retry()} busy={busy} /> : null}
      <View style={s.buttons}>
        {devLock ? null : (
          <PrimaryButton compact label={t('cSetupSave')} onPress={() => void save()} busy={busy} disabled={locked} />
        )}
        {card.locked === true && !devLock && Object.values(texts).some((v) => v.trim() !== '') ? (
          <Txt color={light.danger} accessibilityLiveRegion="polite">
            {t('cSetupUnlockFirst')}
          </Txt>
        ) : null}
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

const s = StyleSheet.create({
  preview: { gap: space.xs, alignItems: 'flex-start' },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
});

// 시스템 상태: server health (checks, background jobs, outside services), the owner's alert settings, the feature
// switches with maintenance mode, and the latest app error reports. Host jobs (update, restart, rollback) are not here
// yet: the card at the top links to the previous console (/admin-legacy/ › 서버), which has them.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  clientErrors,
  getAdminConfig,
  getOpsAlerts,
  opsStatus,
  putAdminConfig,
  putOpsAlerts,
  setFeature,
  useApi,
  type Json,
} from '@uzipsa/api';
import { isMobile, phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { InfoRow, PrimaryButton, SecondaryButton, StatusPill, Txt, light, space, useToast } from '@uzipsa/ui';

import {
  Card,
  LabeledField,
  LegacyConsoleLink,
  Loaded,
  Muted,
  Screen,
  str,
  toInt,
  ToggleRow,
  useAdmin,
  useDevLock,
  useRun,
} from '../kit';

const LEVELS: Record<string, { tone: 'paid' | 'consult' | 'cancelled'; label: MessageKey }> = {
  green: { tone: 'paid', label: 'oLevelGreen' },
  yellow: { tone: 'consult', label: 'oLevelYellow' },
  red: { tone: 'cancelled', label: 'oLevelRed' },
};
const level = (v: unknown) => LEVELS[str(v)] ?? LEVELS.yellow!;

const CHECK_TITLES: Record<string, MessageKey> = {
  db: 'oCheckDb',
  disk: 'oCheckDisk',
  backup: 'oCheckBackup',
  errors: 'oCheckErrors',
  payments: 'oCheckPayments',
  webhook: 'oCheckWebhook',
};
const CHECK_ACTIONS: Record<string, MessageKey> = {
  db: 'oActDb',
  disk: 'oActDisk',
  backup: 'oActBackup',
  errors: 'oActErrors',
  payments: 'oActPayments',
  webhook: 'oActWebhook',
};

/** The value line of a health check. */
export function checkValue(t: T, status: Json, c: Json): string {
  const v = c.value;
  switch (c.key) {
    case 'db': {
      const bytes = Number(((status.db ?? {}) as Json).size_bytes ?? 0);
      return t('oCheckDbValue', { ms: str(v ?? 0), mb: String(Math.round(bytes / 1_048_576)) });
    }
    case 'disk':
      return v == null ? t('oNoData') : t('oCheckDiskValue', { pct: str(v) });
    case 'backup':
      return v == null ? t('oCheckBackupNone') : t('oCheckBackupValue', { hours: str(v) });
    case 'errors':
      return t('oCheckErrorsValue', { count: str(v) });
    case 'payments':
      return t('oCheckPaymentsValue', { count: str(v) });
    default:
      return t('oCheckWebhookValue', { count: str(v) });
  }
}

/** Alert rules the owner can switch off; V1 leaves out partner payouts, tax and unassigned-partner alerts. */
export const ALERT_RULES: Record<string, MessageKey> = {
  sms_failing: 'oRuleSms',
  push_failing: 'oRulePush',
  payment_failing: 'oRulePayment',
  payment_stuck: 'oRuleStuck',
  payment_mismatch: 'oRuleMismatch',
  backup_stale: 'oRuleBackup',
  backup_offsite_failing: 'oRuleBackupOffsite',
  backup_offsite_not_configured: 'oRuleBackupOffsiteNotConfigured',
  backup_uploads_failing: 'oRuleBackupPhotos',
  disk_low: 'oRuleDisk',
  auth_suspicious: 'oRuleAuth',
  otp_volume: 'oRuleOtp',
  same_day_cancel: 'oRuleSameDayCancel',
};

const FLAGS: Record<string, MessageKey> = { booking: 'oFlagBooking', chat: 'oFlagChat', payments: 'oFlagPayments' };

/** Alerts body; null when an hour is outside 0–23 or the phone is not a mobile number. Rules the form hides are kept. */
export function alertsBody(
  saved: Json,
  f: { rules: Record<string, boolean>; from: string; to: string; phone: string },
): Json | null {
  const from = toInt(f.from);
  const to = toInt(f.to);
  const ok = (h: number | null) => h !== null && h >= 0 && h <= 23;
  if (!ok(from) || !ok(to) || (f.phone.trim() !== '' && !isMobile(f.phone))) return null;
  return {
    rules: { ...((saved.rules ?? {}) as Json), ...f.rules },
    quiet_start: from,
    quiet_end: to,
    alert_phone: phoneDigits(f.phone),
  };
}

export default function OpsScreen() {
  const { t } = useT();
  const status = useAdmin(['ops-status'], opsStatus);
  return (
    <Screen>
      <View style={s.end}>
        <SecondaryButton label={t('oRefresh')} onPress={() => void status.refetch()} />
      </View>
      <Card title={t('legacyServerTitle')}>
        <LegacyConsoleLink />
      </Card>
      <Loaded query={status}>{(st) => <Status st={st} />}</Loaded>
      <AlertsSection />
      <ConfigSection />
      <DeveloperGuardSection />
      <ErrorsSection />
    </Screen>
  );
}

function Status({ st }: { st: Json }) {
  const { t } = useT();
  const overall = level(st.level);
  const up = Number(st.uptime_secs ?? 0);
  return (
    <>
      <Card title={t('oOverall')} right={<StatusPill tone={overall.tone} label={t(overall.label)} />}>
        <Muted>{`${t('oVersion')} ${str(st.version)} · ${t('oUptime')} ${t('oUptimeValue', { hours: Math.floor(up / 3600), minutes: Math.floor((up % 3600) / 60) })}`}</Muted>
      </Card>
      <Card title={t('oChecks')}>
        {((st.checks ?? []) as Json[]).map((c) => {
          const lv = level(c.level);
          const action = c.level === 'red' ? CHECK_ACTIONS[str(c.key)] : undefined;
          return (
            <View key={str(c.key)} style={s.check}>
              <View style={s.row}>
                <Txt style={s.grow}>{t(CHECK_TITLES[str(c.key)] ?? 'oCheckWebhook')}</Txt>
                <StatusPill tone={lv.tone} label={t(lv.label)} />
              </View>
              <Muted>{checkValue(t, st, c)}</Muted>
              {action ? <Txt color={light.danger}>{t(action)}</Txt> : null}
            </View>
          );
        })}
      </Card>
      <Card title={t('oJobs')}>
        {((st.jobs ?? []) as Json[]).map((j) => {
          const key = `oJob_${str(j.job)}`;
          const name = t(key as MessageKey);
          return (
            <InfoRow
              key={str(j.job)}
              label={name === key ? str(j.job) : name}
              value={
                j.stalled === true
                  ? t('oJobStalled')
                  : Number(j.errors ?? 0) > 0
                    ? t('oJobErrors', { count: Number(j.errors) })
                    : t('oLevelGreen')
              }
            />
          );
        })}
      </Card>
      <Card title={t('oIntegrations')}>
        {((st.integrations ?? []) as Json[]).map((i) => (
          <InfoRow
            key={str(i.code)}
            label={str(i.code)}
            value={
              i.configured !== true
                ? t('oIntNotSet')
                : i.last_fail_at
                  ? t('oIntLastFail', { at: str(i.last_fail_at), code: str(i.last_error) })
                  : i.last_ok_at
                    ? t('oIntLastOk', { at: str(i.last_ok_at) })
                    : t('oIntNever')
            }
          />
        ))}
      </Card>
    </>
  );
}

function AlertsSection() {
  const alerts = useAdmin(['ops-alerts'], getOpsAlerts);
  return <Loaded query={alerts}>{(a) => <AlertsForm a={a} />}</Loaded>;
}

function AlertsForm({ a }: { a: Json }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const prefs = (a.prefs ?? {}) as Json;
  const saved = (prefs.rules ?? {}) as Record<string, unknown>;
  const [rules, setRules] = useState(() =>
    Object.fromEntries(Object.keys(ALERT_RULES).map((k) => [k, saved[k] !== false])),
  );
  const [from, setFrom] = useState(str(prefs.quiet_start ?? 22));
  const [to, setTo] = useState(str(prefs.quiet_end ?? 8));
  const [phone, setPhone] = useState(str(prefs.alert_phone));
  // Alert settings are the developer's: switching off the backup or security alerts would hide a failing backup.
  const devLock = useDevLock();
  const save = () => {
    const body = alertsBody(prefs, { rules, from, to, phone });
    if (!body) return toast(t('oSaveFailed'));
    void run(() => putOpsAlerts(api, body), { done: 'oSaved' });
  };
  return (
    <Card title={t('oAlerts')}>
      <Muted>{t('oAlertsHint')}</Muted>
      <LabeledField
        label={t('oAlertPhone')}
        hint={t('oAlertPhoneHint')}
        value={phone}
        onChangeText={setPhone}
        keyboardType="phone-pad"
        placeholder={str(a.default_phone)}
        editable={!devLock}
      />
      <Txt variant="label" color={light.inkSoft}>
        {t('oQuietHours')}
      </Txt>
      <Muted>{t('oQuietHint')}</Muted>
      <View style={s.row}>
        <View style={s.grow}>
          <LabeledField
            label={t('oQuietFrom')}
            value={from}
            onChangeText={setFrom}
            keyboardType="number-pad"
            editable={!devLock}
          />
        </View>
        <View style={s.grow}>
          <LabeledField
            label={t('oQuietTo')}
            value={to}
            onChangeText={setTo}
            keyboardType="number-pad"
            editable={!devLock}
          />
        </View>
      </View>
      {Object.entries(ALERT_RULES).map(([k, label]) => (
        <ToggleRow
          key={k}
          label={t(label)}
          value={rules[k] === true}
          onChange={(v) => setRules({ ...rules, [k]: v })}
          disabled={devLock}
        />
      ))}
      {devLock ? (
        <Muted>{t('cDevOnly')}</Muted>
      ) : (
        <PrimaryButton compact label={t('oSave')} onPress={save} busy={busy} />
      )}
    </Card>
  );
}

function ConfigSection() {
  const config = useAdmin(['config'], getAdminConfig);
  return <Loaded query={config}>{(c) => <ConfigForm c={c} />}</Loaded>;
}

function ConfigForm({ c }: { c: Json }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const savedFlags = (c.flags ?? {}) as Record<string, unknown>;
  const m = (c.maintenance ?? {}) as Json;
  const [flags, setFlags] = useState(() =>
    Object.fromEntries(Object.keys(FLAGS).map((k) => [k, savedFlags[k] !== false])),
  );
  const [on, setOn] = useState(m.on === true);
  const [message, setMessage] = useState(str(m.message));
  // Feature switches and maintenance are the developer's: read-only for every other admin.
  const devLock = useDevLock();
  const save = () =>
    void run(
      () =>
        putAdminConfig(api, { ...c, flags: { ...savedFlags, ...flags }, maintenance: { on, message: message.trim() } }),
      { done: 'cSaved' },
    );
  return (
    <Card title={t('oFlags')}>
      {Object.entries(FLAGS).map(([k, label]) => (
        <ToggleRow
          key={k}
          label={t(label)}
          value={flags[k] === true}
          onChange={(v) => setFlags({ ...flags, [k]: v })}
          disabled={devLock}
        />
      ))}
      <ToggleRow
        label={t('oMaintenance')}
        hint={t('oMaintenanceHint')}
        value={on}
        onChange={setOn}
        disabled={devLock}
      />
      <LabeledField
        label={t('oMaintenanceMessage')}
        value={message}
        onChangeText={setMessage}
        multiline
        maxLength={200}
        editable={!devLock}
      />
      {devLock ? (
        <Muted>{t('cDevOnly')}</Muted>
      ) : (
        <PrimaryButton compact label={t('save')} onPress={save} busy={busy} />
      )}
    </Card>
  );
}

/** 개발자 설정: the feature switches, seen only by the developer (the developer lock itself is permanent, never a switch). */
function DeveloperGuardSection() {
  const { t } = useT();
  const api = useApi();
  const { run } = useRun();
  const f = useAdmin(['features'], adminFeatures).data;
  if (f?.viewer_is_developer !== true) return null;
  return (
    <Card title={t('devGuardTitle')}>
      <ToggleRow
        label={t('mfDevSwitch')}
        hint={t('mfDevHint')}
        value={f.features?.staff_mfa === true}
        onChange={(v) => void run(() => setFeature(api, 'staff_mfa', v), { done: 'cSaved' })}
      />
      <ToggleRow
        label={t('phnDevSwitch')}
        hint={t('phnDevHint')}
        value={f.features?.phone_orders === true}
        onChange={(v) => void run(() => setFeature(api, 'phone_orders', v), { done: 'cSaved' })}
      />
      <ToggleRow
        label={t('itkSwitch')}
        hint={t('itkSwitchHint')}
        value={f.features?.intake_link === true}
        onChange={(v) => void run(() => setFeature(api, 'intake_link', v), { done: 'cSaved' })}
      />
      <ToggleRow
        label={t('smsDevSwitch')}
        hint={t('smsDevHint')}
        value={f.features?.['sms.customer'] === true}
        onChange={(v) => void run(() => setFeature(api, 'sms.customer', v), { done: 'cSaved' })}
      />
      <ToggleRow
        label={t('teamAppSwitch')}
        hint={t('teamAppHint')}
        value={f.features?.team_app === true}
        onChange={(v) => void run(() => setFeature(api, 'team_app', v), { done: 'cSaved' })}
      />
      <ToggleRow
        label={t('ldDevSwitch')}
        hint={t('ldDevHint')}
        value={f.features?.leads === true}
        onChange={(v) => void run(() => setFeature(api, 'leads', v), { done: 'cSaved' })}
      />
      <ToggleRow
        label={t('wkSmsSwitch')}
        hint={t('wkSmsHint')}
        value={f.features?.['sms.worker'] === true}
        onChange={(v) => void run(() => setFeature(api, 'sms.worker', v), { done: 'cSaved' })}
      />
    </Card>
  );
}

function ErrorsSection() {
  const { t } = useT();
  const errors = useAdmin(['client-errors'], (api) => clientErrors(api));
  return (
    <Card title={t('oClientErrors')}>
      <Muted>{t('oClientErrorsHint')}</Muted>
      <Loaded query={errors}>
        {(d) =>
          (d.items ?? []).length === 0 ? (
            <Muted>{t('oClientErrorsEmpty')}</Muted>
          ) : (
            <>
              {(d.items ?? []).map((e, i) => (
                <View key={i} style={s.check}>
                  <Txt numberOfLines={2}>{str(e.message)}</Txt>
                  <Muted>{[str(e.app), str(e.version), str(e.at)].filter(Boolean).join(' · ')}</Muted>
                </View>
              ))}
            </>
          )
        }
      </Loaded>
    </Card>
  );
}

const s = StyleSheet.create({
  end: { alignSelf: 'flex-end' },
  row: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  grow: { flex: 1 },
  check: {
    gap: space.xs,
    paddingVertical: space.xs,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
});

// 운영 규칙: owner-editable limits, one group at a time. V1's booking rules are listed first: the 48-hour pay
// deadline and the 7–20 visit hours are fixed on the server; the number of open requests is set here.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { getSettings, putSettings, useApi, type Json, type SettingsGroup } from '@uzipsa/api';
import { FIRST_VISIT_HOUR, LAST_VISIT_HOUR, PAY_REQUEST_HOURS } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, InfoRow, PrimaryButton, TextButton, light, space, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Screen, str, toInt, ToggleRow, useAdmin, useRun } from '../kit';

/** Groups V1 shows: points are off and partner quality is not used. */
export const RULE_GROUPS: { key: SettingsGroup; label: MessageKey }[] = [
  { key: 'business', label: 'rulesGroupBusiness' },
  { key: 'marketing', label: 'rulesGroupMarketing' },
  { key: 'ops', label: 'rulesGroupOps' },
];

/** Keys that belong to features Uzipsa does not have. */
const HIDDEN_KEYS = new Set(['ai_chat_retention_days', 'training_gate_enabled', 'points_adjust_max']);

export interface RuleItem {
  key: string;
  type: 'int' | 'bool' | 'text';
  value: unknown;
  default?: unknown;
  min?: number;
  max?: number;
  max_length?: number;
  tighten?: string | null;
  read_only?: boolean;
  source?: string;
}

/** max_open_quote_requests -> ruleMaxOpenQuoteRequests. */
export const ruleLabelKey = (key: string) =>
  `rule${key.replace(/(^|_)([a-z])/g, (_, __, c: string) => c.toUpperCase())}`;

export function ruleLabel(t: T, key: string): string {
  const k = ruleLabelKey(key);
  const text = t(k as MessageKey);
  return text === k ? key : text;
}

export const ruleText = (i: RuleItem): string | boolean => (i.type === 'bool' ? i.value === true : str(i.value));

/** Changed values only, typed back to the item's kind. `invalid` lists ints that do not parse or fall outside the range. */
export function ruleChanges(items: RuleItem[], edits: Record<string, string | boolean>) {
  const values: Json = {};
  const invalid: string[] = [];
  for (const i of items) {
    if (!(i.key in edits) || i.read_only) continue;
    const e = edits[i.key];
    if (e === ruleText(i)) continue;
    if (i.type === 'bool') values[i.key] = e === true;
    else if (i.type === 'text') values[i.key] = String(e);
    else {
      const n = toInt(String(e));
      if (n === null || (i.min !== undefined && n < i.min) || (i.max !== undefined && n > i.max)) invalid.push(i.key);
      else values[i.key] = n;
    }
  }
  return { values, invalid };
}

export default function RulesScreen() {
  const { t, lang } = useT();
  const [group, setGroup] = useState<SettingsGroup>('business');
  const settings = useAdmin(['settings', group], (api) => getSettings(api, group));
  const hour = (h: number) =>
    new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', { hour: 'numeric', timeZone: 'UTC' }).format(
      Date.UTC(2000, 0, 1, h),
    );
  return (
    <Screen>
      <Card title={t('rulesV1Title')}>
        <InfoRow label={t('rulesV1PayHours')} value={t('rulesV1Hours', { n: PAY_REQUEST_HOURS })} />
        <InfoRow label={t('rulesV1VisitHours')} value={`${hour(FIRST_VISIT_HOUR)} – ${hour(LAST_VISIT_HOUR)}`} />
        <Muted>{t('rulesV1Fixed')}</Muted>
      </Card>
      <Muted>{t('rulesIntro')}</Muted>
      <FilterChips
        options={RULE_GROUPS.map((g) => ({ key: g.key, label: t(g.label) }))}
        value={group}
        onChange={setGroup}
      />
      <Loaded query={settings}>
        {(d) => (
          <GroupForm
            key={group}
            group={group}
            items={((d.items ?? []) as RuleItem[]).filter((i) => !HIDDEN_KEYS.has(i.key))}
          />
        )}
      </Loaded>
    </Screen>
  );
}

function GroupForm({ group, items }: { group: SettingsGroup; items: RuleItem[] }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [edits, setEdits] = useState<Record<string, string | boolean>>(() =>
    Object.fromEntries(items.map((i) => [i.key, ruleText(i)])),
  );
  const save = () => {
    const { values, invalid } = ruleChanges(items, edits);
    if (invalid.length > 0) return toast(`${ruleLabel(t, invalid[0] as string)} · ${t('rulesRange')}`);
    if (Object.keys(values).length === 0) return toast(t('rulesNoChanges'));
    void run(() => putSettings(api, group, { values }), { done: 'rulesSaved' });
  };
  const reset = (key: string) =>
    void run(() => putSettings(api, group, { values: { [key]: null } }), { done: 'rulesSaved' });
  return (
    <Card>
      {items.map((i) => (
        <View key={i.key} style={s.item}>
          {i.type === 'bool' ? (
            <ToggleRow
              label={ruleLabel(t, i.key)}
              value={edits[i.key] === true}
              disabled={i.read_only}
              onChange={(v) => setEdits({ ...edits, [i.key]: v })}
            />
          ) : (
            <LabeledField
              label={ruleLabel(t, i.key)}
              value={String(edits[i.key] ?? '')}
              onChangeText={(v) => setEdits({ ...edits, [i.key]: v })}
              editable={!i.read_only}
              keyboardType={i.type === 'int' ? 'number-pad' : 'default'}
              maxLength={i.max_length}
              hint={hintFor(t, i)}
            />
          )}
          {i.source === 'db' && !i.read_only ? (
            <TextButton label={t('rulesReset')} color={light.inkSoft} onPress={() => reset(i.key)} />
          ) : null}
        </View>
      ))}
      <PrimaryButton label={t('rulesSave')} onPress={save} busy={busy} />
    </Card>
  );
}

function hintFor(t: T, i: RuleItem): string {
  if (i.read_only) return t('rulesReadOnly');
  const parts: string[] = [];
  if (i.type === 'int' && i.min !== undefined && i.max !== undefined)
    parts.push(`${t('rulesRange')} ${i.min}–${i.max}`);
  const tighten = str(i.tighten).toLowerCase();
  if (tighten === 'up') parts.push(t('rulesTightenUp'));
  if (tighten === 'down') parts.push(t('rulesTightenDown'));
  return parts.join(' · ');
}

const s = StyleSheet.create({ item: { gap: space.xs } });

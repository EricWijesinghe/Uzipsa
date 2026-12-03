// 운영 규칙: owner-editable limits, one group at a time. V1's booking rules (time to pay after a payment request, the
// visit hours a payment request may name, open requests per customer) are business settings edited here.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { getSettings, putSettings, useApi, type Json, type SettingsGroup } from '@uzipsa/api';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, TextButton, light, space, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Screen, str, toInt, ToggleRow, useAdmin, useDevLock, useRun } from '../kit';

/** Groups V1 shows: points are off and partner quality is not used. */
export const RULE_GROUPS: { key: SettingsGroup; label: MessageKey }[] = [
  { key: 'business', label: 'rulesGroupBusiness' },
  { key: 'marketing', label: 'rulesGroupMarketing' },
  { key: 'ops', label: 'rulesGroupOps' },
  { key: 'access', label: 'rulesGroupAccess' },
  // The developer's emergency stop of a switched-over old system (the server turns these on only from its checklist).
  { key: 'cutover', label: 'rulesGroupCutover' },
];

/** Keys that belong to features Uzipsa does not have; V1 is consultation-first only, so that switch stays on. */
const HIDDEN_KEYS = new Set(['ai_chat_retention_days', 'training_gate_enabled', 'points_adjust_max', 'consult_first']);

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
  /** Set here: a developer-only key shown to anyone else (read-only, with the 개발자만 note). */
  dev_only?: boolean;
  /** Text keys that take one word of a list (the sign-in minimums, M10.2). */
  choices?: string[];
}

/**
 * Keys only the developer writes (the server's SettingsRegistry.critical): maintenance, backup and disk alerts, switches,
 * the admin sign-in minimum and stale admins.
 */
export const devOnlyKey = (key: string) =>
  /^(maintenance_|backup_|disk_|feature\.|auth_min_admin$)/.test(key) || key === 'stale_includes_admins';

/** The items as this viewer may edit them: developer-only keys turn read-only for everyone but the developer. */
export const viewerItems = (items: RuleItem[], devLock: boolean): RuleItem[] =>
  items.map((i) => (devLock && devOnlyKey(i.key) ? { ...i, read_only: true, dev_only: true } : i));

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
  const { t } = useT();
  const [group, setGroup] = useState<SettingsGroup>('business');
  const settings = useAdmin(['settings', group], (api) => getSettings(api, group));
  const devLock = useDevLock();
  return (
    <Screen>
      <Muted>{t('rulesIntro')}</Muted>
      <FilterChips
        inset={0}
        options={RULE_GROUPS.map((g) => ({ key: g.key, label: t(g.label) }))}
        value={group}
        onChange={setGroup}
      />
      <Loaded query={settings}>
        {(d) => (
          <GroupForm
            key={group}
            group={group}
            items={viewerItems(
              ((d.items ?? []) as RuleItem[]).filter((i) => !HIDDEN_KEYS.has(i.key)),
              devLock,
            )}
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
              hint={i.dev_only ? t('cDevOnly') : undefined}
              value={edits[i.key] === true}
              disabled={i.read_only}
              onChange={(v) => setEdits({ ...edits, [i.key]: v })}
            />
          ) : i.choices ? (
            <ChoiceRow
              item={i}
              value={String(edits[i.key] ?? '')}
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
      <PrimaryButton compact label={t('rulesSave')} onPress={save} busy={busy} />
    </Card>
  );
}

/** One word of a fixed list; read-only items show their value with the note. */
function ChoiceRow({ item, value, onChange }: { item: RuleItem; value: string; onChange: (v: string) => void }) {
  const { t } = useT();
  const label = (c: string) => t(`ruleChoice_${c}` as MessageKey);
  return (
    <View style={s.item}>
      <Muted>{ruleLabel(t, item.key)}</Muted>
      {item.read_only ? (
        <Muted>{`${label(value)} · ${hintFor(t, item)}`}</Muted>
      ) : (
        <FilterChips
          inset={0}
          options={(item.choices ?? []).map((c) => ({ key: c, label: label(c) }))}
          value={value}
          onChange={onChange}
        />
      )}
    </View>
  );
}

function hintFor(t: T, i: RuleItem): string {
  if (i.dev_only) return t('cDevOnly');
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

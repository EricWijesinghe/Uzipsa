// 갱신 일정 (M5.2c, from the previous console): domain, hosting and account renewal dates; the owner gets texts 30
// and 7 days before each one. The keys check row follows the last upload test and cannot be edited here.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminRenewalCreate,
  adminRenewalDelete,
  adminRenewals,
  adminRenewalUpdate,
  useApi,
  type Renewal,
  type RenewalInput,
} from '@uzipsa/api';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, DialogScroll, LabeledField, Loaded, Muted, Reveal, Screen, useAdmin, useRun } from '../kit';

export const KEYS_TEST_ID = 'keys_test';
const KIND_KEYS: Record<string, MessageKey> = {
  domain: 'rnwKindDomain',
  domain_alias: 'rnwKindDomainAlias',
  hosting: 'rnwKindHosting',
  apple: 'rnwKindApple',
  solapi: 'rnwKindSolapi',
  storage: 'rnwKindStorage',
  other: 'rnwKindOther',
};
// Until the list loads; then the server's own `kinds` list.
const KINDS = Object.keys(KIND_KEYS);
const NAME_MAX = 80;

export const kindLabel = (t: T, kind: string) =>
  t(KIND_KEYS[kind] ?? (kind === KEYS_TEST_ID ? 'rnwKindKeysTest' : 'rnwKindOther'));

export const daysText = (t: T, left: number) =>
  left < 0 ? t('rnwOverdue') : left === 0 ? t('rnwToday') : t('rnwDaysLeft', { n: left });

/** True for a real calendar day written YYYY-MM-DD. */
export function isDay(text: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(text)) return false;
  const d = new Date(`${text}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === text;
}

/** The request body, or the message key of the first problem (the server checks the same). */
export function renewalDraft(kind: string, name: string, due: string): RenewalInput | MessageKey {
  const n = name.trim();
  // Code points, as the server counts (an emoji is one character, two UTF-16 units).
  if (n === '' || [...n].length > NAME_MAX) return 'rnwNameError';
  if (!isDay(due.trim())) return 'rnwDateError';
  return { kind, name: n, due_on: due.trim() };
}

export default function RenewalsScreen() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const list = useAdmin(['renewals'], adminRenewals);
  // The last opened item stays mounted so the dialogs fade out; `opened` gives each opening a fresh form.
  const [form, setForm] = useState<{ item: Renewal | null; n: number; open: boolean } | null>(null);
  const [removing, setRemoving] = useState<Renewal | null>(null);
  const edit = (item: Renewal | null) => setForm({ item, n: (form?.n ?? 0) + 1, open: true });
  const remove = async () => {
    const target = removing;
    if (!target) return;
    const ok = await run(() => adminRenewalDelete(api, target.id), { done: 'rnwDeleted' });
    if (ok !== undefined) setRemoving(null);
  };
  return (
    <Screen>
      <Muted>{t('rnwIntro')}</Muted>
      <View style={s.add}>
        <PrimaryButton compact label={t('rnwAdd')} onPress={() => edit(null)} />
      </View>
      <Loaded query={list}>
        {(body) => (
          <Card>
            <Reveal show={body.items.length === 0}>
              <Muted>{t('rnwEmpty')}</Muted>
            </Reveal>
            {body.items.map((item) => (
              <RenewalRow key={item.id} item={item} onEdit={() => edit(item)} onDelete={() => setRemoving(item)} />
            ))}
          </Card>
        )}
      </Loaded>
      {form ? (
        <RenewalForm
          key={form.n}
          item={form.item}
          kinds={list.data?.kinds ?? KINDS}
          visible={form.open}
          onClose={() => setForm({ ...form, open: false })}
        />
      ) : null}
      <GlassDialog
        visible={removing !== null}
        title={t('rnwDelete')}
        body={t('rnwDeleteAsk')}
        confirmLabel={t('rnwDelete')}
        danger
        cancelLabel={t('rnwCancel')}
        busy={busy}
        onCancel={() => setRemoving(null)}
        onConfirm={() => void remove()}
      />
    </Screen>
  );
}

function RenewalRow({ item, onEdit, onDelete }: { item: Renewal; onEdit: () => void; onDelete: () => void }) {
  const { t } = useT();
  const keys = item.id === KEYS_TEST_ID;
  return (
    <View style={s.row}>
      <Txt variant="label" color={item.days_left <= 7 ? light.danger : light.inkSoft} style={s.left}>
        {daysText(t, item.days_left)}
      </Txt>
      <View style={s.grow}>
        <Txt weight="700">{item.name}</Txt>
        <Muted>{`${kindLabel(t, item.kind)} · ${t('rnwDate')}: ${item.due_on}`}</Muted>
        {keys ? <Muted>{t('rnwKeysNote')}</Muted> : null}
      </View>
      {keys ? null : (
        <View style={s.buttons}>
          <TextButton label={t('rnwEdit')} onPress={onEdit} />
          <TextButton label={t('rnwDelete')} color={light.danger} onPress={onDelete} />
        </View>
      )}
    </View>
  );
}

function RenewalForm({
  item,
  kinds,
  visible,
  onClose,
}: {
  item: Renewal | null;
  kinds: readonly string[];
  visible: boolean;
  onClose: () => void;
}) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  // An item keeps its kind on edit, even one this console has no label for yet.
  const [kind, setKind] = useState(item?.kind ?? kinds[0] ?? 'domain');
  const [name, setName] = useState(item?.name ?? '');
  const [due, setDue] = useState(item?.due_on ?? '');
  // The last problem stays set so its line fades out with its text.
  const [problem, setProblem] = useState<MessageKey | null>(null);
  const [showProblem, setShowProblem] = useState(false);
  const save = async () => {
    const draft = renewalDraft(kind, name, due);
    setShowProblem(typeof draft === 'string');
    if (typeof draft === 'string') return setProblem(draft);
    const ok = await run(() => (item ? adminRenewalUpdate(api, item.id, draft) : adminRenewalCreate(api, draft)), {
      done: 'rnwSaved',
      failure: () => t('rnwFailed'),
    });
    if (ok !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t(item ? 'rnwEdit' : 'rnwAdd')}
      confirmLabel={t('rnwSave')}
      cancelLabel={t('rnwCancel')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void save()}
    >
      <DialogScroll>
        <LabeledField label={t('rnwName')} value={name} onChangeText={setName} />
        <Txt weight="700">{t('rnwKind')}</Txt>
        <FilterChips
          inset={0}
          wrap
          options={(kinds.includes(kind) ? kinds : [...kinds, kind]).map((k) => ({ key: k, label: kindLabel(t, k) }))}
          value={kind}
          onChange={setKind}
        />
        <LabeledField
          label={t('rnwDate')}
          hint="YYYY-MM-DD"
          value={due}
          onChangeText={setDue}
          placeholder="2027-01-31"
        />
        <Muted>{t('rnwSmsNote')}</Muted>
        <Reveal show={showProblem}>
          {problem ? (
            <Txt variant="small" color={light.danger} accessibilityRole="alert">
              {t(problem)}
            </Txt>
          ) : null}
        </Reveal>
      </DialogScroll>
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  add: { alignSelf: 'flex-start' },
  grow: { flex: 1, gap: 2 },
  left: { minWidth: 72 },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    flexWrap: 'wrap',
    gap: space.md,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md },
});

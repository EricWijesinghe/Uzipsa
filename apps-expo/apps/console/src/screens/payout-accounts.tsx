// 지급 계좌 승인 (M2.4 maker-checker, admins only, under 재무): payee account changes waiting for approval, each with
// bank, last four digits, holder and who typed it. Another admin approves (the password again); the one who typed it
// never sees the button. An admin types the account for a team leader or worker (no partner app), and it then waits
// for someone else. The account number never comes back from the server.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminPros,
  approvePayoutAccount,
  changePayoutAccount,
  payoutAccounts,
  useApi,
  useSession,
  type Json,
} from '@uzipsa/api';
import { useT, type T } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, SecondaryButton, Txt, space } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, LegacyConsoleLink, Loaded, Muted, Screen, str, useAdmin, useRun } from '../kit';

/** Who typed the change: the payee, the viewer (who then cannot approve it) or another admin. */
export function payeeBy(t: T, row: Json, me: string | null): string {
  if (row.changed_by == null) return t('cPayeeBySelf');
  if (row.changed_by === me) return t('cPayeeByMe');
  return t('cPayeeByStaff', { name: str(row.changed_by_name) || '-' });
}

/** The approve button shows only to an admin who did not type the change, and only with the change's time to bind to. */
export const canApprove = (row: Json, me: string | null) =>
  row.verified_at == null && typeof row.changed_at === 'string' && row.changed_by !== me;

/** Team leaders, workers and the pool row: the payees without a partner app. */
export const crewPros = (pros: Json[]) => pros.filter((p) => p.kind === 'crew' || p.kind === 'pool');

/** Every field filled, else null. The server checks the digits and the bank. */
export function payeeAccountBody(bank: string, account: string, holder: string) {
  if (!bank.trim() || !account.trim() || !holder.trim()) return null;
  return { bank: bank.trim(), account_number: account.trim(), holder: holder.trim() };
}

export default function PayoutAccountsScreen() {
  const { t } = useT();
  const pending = useAdmin(['payout-accounts', 'pending'], (a) => payoutAccounts(a));
  const [typing, setTyping] = useState(false);
  const typingHeld = useHeld(typing || null);
  return (
    <Screen>
      <Card
        title={t('cPayeeTitle')}
        right={<PrimaryButton compact label={t('cPayeeType')} onPress={() => setTyping(true)} />}
      >
        <Muted>{t('cPayeeHint')}</Muted>
        <Loaded query={pending}>
          {(d) =>
            d.items.length === 0 ? (
              <>
                <Txt weight="700">{t('cPayeeEmpty')}</Txt>
                <Muted>{t('v9PayeeEmptyHint')}</Muted>
              </>
            ) : (
              <>
                {d.items.map((row) => (
                  <PendingRow key={str(row.pro_id)} row={row} />
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
      {typingHeld ? <TypeDialog visible={typing} onClose={() => setTyping(false)} /> : null}
      <LegacyConsoleLink />
    </Screen>
  );
}

function PendingRow({ row }: { row: Json }) {
  const { t } = useT();
  const api = useApi();
  const { subject } = useSession();
  const { run, busy } = useRun();
  const approve = () =>
    void run(() => approvePayoutAccount(api, str(row.pro_id), str(row.changed_at)), { done: 'cPayeeApproved' });
  return (
    <View style={s.row}>
      <View style={s.text}>
        <Txt>
          {t('cPayeeLine', {
            name: str(row.pro_name) || '-',
            bank: str(row.bank),
            last4: str(row.account_last4),
            holder: str(row.holder),
          })}
        </Txt>
        <Muted>{payeeBy(t, row, subject)}</Muted>
      </View>
      {canApprove(row, subject) ? (
        <SecondaryButton label={t('cPayeeApprove')} onPress={approve} disabled={busy} />
      ) : null}
    </View>
  );
}

function TypeDialog({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const pros = useAdmin(['pros'], adminPros);
  const crew = crewPros(pros.data ?? []);
  const [pro, setPro] = useState('');
  const [form, setForm] = useState({ bank: '', account: '', holder: '' });
  const chosen = pro || str(crew[0]?.id);
  const body = payeeAccountBody(form.bank, form.account, form.holder);
  const field = (key: keyof typeof form) => (text: string) => setForm((f) => ({ ...f, [key]: text }));
  const save = async () => {
    if (!body || !chosen) return;
    const out = await run(() => changePayoutAccount(api, chosen, body), { done: 'cPayeeTyped' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('cPayeeType')}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      confirmDisabled={!body || !chosen}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void save()}
    >
      <Txt variant="label">{t('cPayeePro')}</Txt>
      {crew.length === 0 ? (
        <Muted>{t('cPayeeNoCrew')}</Muted>
      ) : (
        <FilterChips
          wrap
          inset={0}
          value={chosen}
          onChange={setPro}
          options={crew.map((p) => ({ key: str(p.id), label: str(p.name) || str(p.team_name) || '-' }))}
        />
      )}
      <LabeledField label={t('cBank')} value={form.bank} onChangeText={field('bank')} />
      <LabeledField
        label={t('cAccountNumber')}
        value={form.account}
        onChangeText={field('account')}
        keyboardType="number-pad"
      />
      <LabeledField label={t('cHolder')} value={form.holder} onChangeText={field('holder')} />
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center', gap: space.sm, flexWrap: 'wrap', paddingVertical: space.xs },
  text: { flex: 1, minWidth: 200, gap: space.xs },
});

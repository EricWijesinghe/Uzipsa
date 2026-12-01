// 예약금 · 입금 (M2.4, shown only while the server's feature.office_money is on): text the customer the 예약금 Toss link,
// confirm a bank transfer as the deposit (admin, password again), and ask for a refund to a typed bank account on a
// booking paid by transfer (admin, password again; a second admin approves it in the refund requests card).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { confirmDeposit, requestManualRefund, sendDepositLink, useApi, useSession, type Booking } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { SecondaryButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Muted, str, toInt, useRun } from '../kit';
import { isAdmin } from '../nav';

/** What `GET /admin/bookings/{id}` reports under `office`. */
export interface Office {
  enabled?: boolean;
  payment_mode?: string | null;
  depositor_name?: string | null;
  channel?: string | null;
}

type Ask = 'link' | 'confirm' | 'refund' | null;

/** Which office money actions fit this booking and viewer. */
export function officeActions(b: Pick<Booking, 'status' | 'deposit'>, office: Office | undefined, admin: boolean) {
  const open = b.status === 0 && (b.deposit ?? 0) > 0;
  const offline = office?.payment_mode === 'offline';
  return {
    link: !!office?.enabled && open && !offline,
    // An app booking pays in the app (the server answers 409 app_booking).
    confirm: !!office?.enabled && open && admin && office?.channel !== 'app',
    // A refund usually follows the cancel, so a cancelled booking keeps it.
    refund: !!office?.enabled && offline && admin,
  };
}

/** The manual refund form: a positive whole amount and every field filled, else null. */
export function manualRefundBody(amount: string, bank: string, account: string, holder: string) {
  const n = toInt(amount);
  if (n === null || n <= 0 || !bank.trim() || !account.trim() || !holder.trim()) return null;
  return { amount: n, bank: bank.trim(), account_number: account.trim(), holder: holder.trim() };
}

export function OfficeMoney({ b, office }: { b: Booking; office: Office | undefined }) {
  const { t, won } = useT();
  const api = useApi();
  const toast = useToast();
  const { role } = useSession();
  const { run, busy } = useRun();
  const [ask, setAsk] = useState<Ask>(null);
  const [link, setLink] = useState<string | null>(null);
  const [depositor, setDepositor] = useState('');
  const [form, setForm] = useState({ amount: '', bank: '', account: '', holder: office?.depositor_name ?? '' });
  const can = officeActions(b, office, isAdmin(role));
  if (!can.link && !can.confirm && !can.refund && office?.payment_mode !== 'offline') return null;
  const refundBody = manualRefundBody(form.amount, form.bank, form.account, form.holder);
  const close = () => setAsk(null);
  const sendLink = async () => {
    const out = await run(() => sendDepositLink(api, b.id));
    if (!out) return;
    if (out.sent) toast(t('cDepositLinkSent'));
    else {
      setLink(out.url);
      setAsk('link');
    }
  };
  const confirm = async () => {
    const out = await run(() => confirmDeposit(api, b.id, depositor.trim()), { done: 'cDepositConfirmed' });
    if (out !== undefined) close();
  };
  const refund = async () => {
    if (!refundBody) return;
    const out = await run(() => requestManualRefund(api, b.id, refundBody), { done: 'cManualRefundQueued' });
    if (out !== undefined) close();
  };
  const field = (key: keyof typeof form) => (text: string) => setForm((f) => ({ ...f, [key]: text }));
  return (
    <Card title={t('cOfficeMoneyTitle')}>
      {office?.payment_mode === 'offline' ? (
        <Muted>{t('cOfflinePaid', { name: str(office.depositor_name) || '-' })}</Muted>
      ) : null}
      <View style={s.actions}>
        {can.link ? (
          <SecondaryButton label={t('cDepositLinkSend')} onPress={() => void sendLink()} disabled={busy} />
        ) : null}
        {can.confirm ? <SecondaryButton label={t('cDepositConfirm')} onPress={() => setAsk('confirm')} /> : null}
        {can.refund ? <SecondaryButton label={t('cManualRefund')} onPress={() => setAsk('refund')} /> : null}
      </View>
      <GlassDialog
        visible={ask === 'link'}
        title={t('cDepositLinkSend')}
        body={t('cDepositLinkNotSent')}
        confirmLabel={t('ok')}
        cancelLabel={t('cancel')}
        onCancel={close}
        onConfirm={close}
      >
        <Txt selectable>{link ?? ''}</Txt>
      </GlassDialog>
      <GlassDialog
        visible={ask === 'confirm'}
        title={t('cDepositConfirm')}
        body={t('cDepositConfirmAsk', { amount: won(b.deposit ?? 0) })}
        confirmLabel={t('cDepositConfirm')}
        cancelLabel={t('cancel')}
        confirmDisabled={!depositor.trim()}
        busy={busy}
        onCancel={close}
        onConfirm={() => void confirm()}
      >
        <LabeledField label={t('cDepositorName')} value={depositor} onChangeText={setDepositor} />
      </GlassDialog>
      <GlassDialog
        visible={ask === 'refund'}
        title={t('cManualRefund')}
        body={t('cManualRefundAsk')}
        confirmLabel={t('cManualRefund')}
        cancelLabel={t('cancel')}
        confirmDisabled={!refundBody}
        danger
        busy={busy}
        onCancel={close}
        onConfirm={() => void refund()}
      >
        <LabeledField
          label={t('cManualRefundAmount')}
          value={form.amount}
          onChangeText={field('amount')}
          keyboardType="number-pad"
        />
        <LabeledField label={t('cBank')} value={form.bank} onChangeText={field('bank')} />
        <LabeledField
          label={t('cAccountNumber')}
          value={form.account}
          onChangeText={field('account')}
          keyboardType="number-pad"
        />
        <LabeledField label={t('cHolder')} value={form.holder} onChangeText={field('holder')} />
        {form.amount.trim() && toInt(form.amount) === null ? (
          <Txt color={light.danger}>{t('cRefundInvalid')}</Txt>
        ) : null}
      </GlassDialog>
    </Card>
  );
}

const s = StyleSheet.create({
  actions: { flexDirection: 'row', gap: space.sm, flexWrap: 'wrap' },
});

// 지급 dialogs (M5.2a, ported from the previous console): the payout run's date, the reason a payout failed, the bank
// details for a manual transfer, the owner's not-sent check, the payee's tax type and the Toss seller form. Every call
// goes through useRun, so the server's password step-up and its error copy apply.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  payoutAccountReveal,
  payoutAction,
  payoutNotSent,
  registerTossSeller,
  runPayouts,
  setPayeeTaxType,
  useApi,
  type Json,
  type TossSellerInput,
} from '@uzipsa/api';
import { dateLabel, seoulDate, shiftMonth } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { CheckRow, FilterChips, MonthCalendar, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { DialogScroll, LabeledField, Muted, str, useRun } from '../kit';

export type PayoutDialog = { kind: 'run' } | { kind: 'fail' | 'account' | 'notSent' | 'tax' | 'seller'; payout: Json };

/** What a payout pays out: the net after withholding, or the gross on an older row without the split. */
export const payoutNet = (p: Json) => Number(p.net ?? p.amount ?? 0);

const digits = (v: string) => v.replace(/\D/g, '');
const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;
const REGISTRATION_DIGITS = 10;
/** The server refuses a longer failure reason (reason_required). */
const REASON_MAX = 200;

/** The seller form as the server takes it, or null while a field is missing or malformed (the server checks again). */
export function sellerBody(f: {
  type: 'individual' | 'company';
  name: string;
  representative: string;
  registrationNo: string;
  email: string;
  phone: string;
}): TossSellerInput | null {
  const company = f.type === 'company';
  const phone = digits(f.phone);
  if (!f.name.trim() || !EMAIL.test(f.email.trim()) || (phone.length !== 10 && phone.length !== 11)) return null;
  if (company && (!f.representative.trim() || digits(f.registrationNo).length !== REGISTRATION_DIGITS)) return null;
  return {
    business_type: f.type,
    name: f.name.trim(),
    ...(company ? { representative: f.representative.trim(), registration_no: digits(f.registrationNo) } : {}),
    email: f.email.trim(),
    phone,
  };
}

/** The open dialog; it fades out on close and starts fresh on the next open. `onRan` follows a payout run. */
export function PayoutDialogs({
  dialog,
  onClose,
  onRan,
}: {
  dialog: PayoutDialog | null;
  onClose: () => void;
  onRan: () => void;
}) {
  const held = useHeld(dialog);
  if (!held) return null;
  const visible = dialog !== null;
  const props = { visible, onClose };
  if (held.kind === 'run') return <RunDialog {...props} onRan={onRan} />;
  const key = `${held.kind}:${str(held.payout.id)}`;
  switch (held.kind) {
    case 'fail':
      return <FailDialog key={key} {...props} payout={held.payout} />;
    case 'account':
      return <AccountDialog key={key} {...props} payout={held.payout} />;
    case 'notSent':
      return <NotSentDialog key={key} {...props} payout={held.payout} />;
    case 'tax':
      return <TaxDialog key={key} {...props} payout={held.payout} />;
    default:
      return <SellerDialog key={key} {...props} payout={held.payout} />;
  }
}

interface Props {
  visible: boolean;
  onClose: () => void;
  payout: Json;
}

/** The server builds payouts for everything due by the day; a future day is refused, so it cannot be picked. */
function RunDialog({ visible, onClose, onRan }: Omit<Props, 'payout'> & { onRan: () => void }) {
  const { t, lang, monthTitle } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const today = seoulDate();
  const [date, setDate] = useState(today);
  const [month, setMonth] = useState(() => ({ year: Number(today.slice(0, 4)), month: Number(today.slice(5, 7)) }));
  const confirm = async () => {
    const rows = await run(() => runPayouts(api, date));
    if (rows === undefined) return;
    toast(t('poRequestedToast', { n: String(rows.length) }));
    onClose();
    onRan();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('cRunPayouts')}
      confirmLabel={t('cRunPayouts')}
      cancelLabel={t('cancel')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void confirm()}
    >
      <Txt variant="label" color={light.inkSoft}>
        {`${t('cPayoutDate')} · ${dateLabel(date, lang)}`}
      </Txt>
      <MonthCalendar
        year={month.year}
        month={month.month}
        today={today}
        selected={date}
        lang={lang}
        labels={{
          title: monthTitle(month.year, month.month),
          prev: t('calPrevMonth'),
          next: t('calNextMonth'),
          count: (d) => dateLabel(d, lang),
        }}
        isDisabled={(d) => d > today}
        onSelect={(d) => (d > today ? undefined : setDate(d))}
        onMonth={(by) => setMonth(shiftMonth(month.year, month.month, by))}
      />
    </GlassDialog>
  );
}

function FailDialog({ visible, onClose, payout }: Props) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [reason, setReason] = useState('');
  const confirm = async () => {
    const out = await run(() => payoutAction(api, str(payout.id), 'fail', reason.trim()), { done: 'cDone' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('poReasonTitle')}
      confirmLabel={t('poMarkFailed')}
      cancelLabel={t('close')}
      confirmDisabled={!reason.trim()}
      danger
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void confirm()}
    >
      <LabeledField
        label={t('poReasonTitle')}
        placeholder={t('poReasonHint')}
        value={reason}
        onChangeText={setReason}
        maxLength={REASON_MAX}
      />
    </GlassDialog>
  );
}

/** Asks for the account only when the admin opens it (each reveal is audit-logged), and never keeps it after closing. */
function AccountDialog({ visible, onClose: close, payout }: Props) {
  const { t, won } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [account, setAccount] = useState<{ bank: string; holder: string; account: string; amount: number } | null>(
    null,
  );
  const reveal = async () => {
    const a = await run(() => payoutAccountReveal(api, str(payout.id)));
    if (a !== undefined) setAccount(a);
  };
  // Forgets the number on close: a reopen during the fade-out reuses this dialog and must reveal (and audit) again.
  const onClose = () => {
    setAccount(null);
    close();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('poAccountTitle')}
      confirmLabel={account ? t('close') : t('poShowAccount')}
      cancelLabel={t('close')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => (account ? onClose() : void reveal())}
    >
      {account ? (
        <Txt selectable>
          {t('poAccountBody', {
            holder: account.holder,
            bank: account.bank,
            account: account.account,
            amount: won(account.amount),
          })}
        </Txt>
      ) : (
        <Txt>{`${str(payout.pro_name)} · ${str(payout.bank)} ${str(payout.account_last4)}`}</Txt>
      )}
      <Muted>{t('poRevealNote')}</Muted>
    </GlassDialog>
  );
}

/** What to check in the Toss dashboard; the confirm stays off until the owner ticks that they checked. */
function NotSentDialog({ visible, onClose, payout }: Props) {
  const { t, won } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [checked, setChecked] = useState(false);
  const confirm = async () => {
    const out = await run(() => payoutNotSent(api, str(payout.id)), { done: 'poNotSentDone' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('poNotSentTitle')}
      confirmLabel={t('poNotSentConfirm')}
      cancelLabel={t('close')}
      confirmDisabled={!checked}
      danger
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void confirm()}
    >
      <DialogScroll>
        <Txt>{t('poNotSentBody', { name: str(payout.pro_name), amount: won(payoutNet(payout)) })}</Txt>
        <Txt weight="600" color={light.danger}>
          {t('poNotSentWarning')}
        </Txt>
        <CheckRow label={t('poNotSentChecked')} checked={checked} onChange={setChecked} />
      </DialogScroll>
    </GlassDialog>
  );
}

/** Withholding moves payout money, so the server asks for the password again; payouts already made keep theirs. */
function TaxDialog({ visible, onClose, payout }: Props) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const current = payout.tax_type === 'business' ? 'business' : 'freelancer';
  const [type, setType] = useState<'freelancer' | 'business'>(current);
  const confirm = async () => {
    const out = await run(() => setPayeeTaxType(api, str(payout.pro_id), type), { done: 'cDone' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('tTaxType')}
      confirmLabel={t('save')}
      cancelLabel={t('close')}
      confirmDisabled={type === payout.tax_type}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void confirm()}
    >
      <Txt>{str(payout.pro_name)}</Txt>
      <FilterChips
        wrap
        inset={0}
        value={type}
        onChange={setType}
        options={[
          { key: 'freelancer', label: t('tTaxFreelancer') },
          { key: 'business', label: t('tTaxBusiness') },
        ]}
      />
    </GlassDialog>
  );
}

/** Toss needs the payee registered as a seller before it sends money; re-registering is safe after an account change. */
function SellerDialog({ visible, onClose, payout }: Props) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [f, setF] = useState({
    type: 'individual' as 'individual' | 'company',
    name: '',
    representative: '',
    registrationNo: '',
    email: '',
    phone: '',
  });
  const body = sellerBody(f);
  const field = (key: Exclude<keyof typeof f, 'type'>) => (text: string) => setF((v) => ({ ...v, [key]: text }));
  const confirm = async () => {
    if (!body) return;
    const r = await run(() => registerTossSeller(api, str(payout.pro_id), body));
    if (r === undefined) return;
    toast(t('poSellerDone', { status: r.seller_status }));
    onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('poSellerTitle')}
      confirmLabel={t('poSellerSubmit')}
      cancelLabel={t('close')}
      confirmDisabled={!body}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void confirm()}
    >
      <DialogScroll>
        <Muted>{t('poSellerHint')}</Muted>
        <FilterChips
          wrap
          inset={0}
          value={f.type}
          onChange={(type) => setF((v) => ({ ...v, type }))}
          options={[
            { key: 'individual', label: t('poSellerIndividual') },
            { key: 'company', label: t('poSellerCompany') },
          ]}
        />
        <LabeledField label={t('poSellerName')} value={f.name} onChangeText={field('name')} />
        {f.type === 'company' ? (
          <View style={s.company}>
            <LabeledField
              label={t('poSellerRepresentative')}
              value={f.representative}
              onChangeText={field('representative')}
            />
            <LabeledField
              label={t('poSellerRegNo')}
              value={f.registrationNo}
              onChangeText={field('registrationNo')}
              keyboardType="number-pad"
            />
          </View>
        ) : null}
        <LabeledField
          label={t('poSellerEmail')}
          value={f.email}
          onChangeText={field('email')}
          keyboardType="email-address"
          autoCapitalize="none"
        />
        <LabeledField
          label={t('poSellerPhone')}
          value={f.phone}
          onChangeText={field('phone')}
          keyboardType="phone-pad"
        />
      </DialogScroll>
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  company: { gap: space.sm },
});

// 예약 상세 (k07, design v1.9): one block of facts under hairlines, and in V1 only two status actions: 완료 처리 (paid,
// no partner; confirmed in k07a) and 취소 · 환불 (status 0..2, idempotent; k07b prefills the refund the cancel policy
// gives, an empty box refunds everything paid, a typed amount at most that). Done or cancelled bookings get no action
// block; consultation bookings get the pay-in-chat note instead.
// A consultant's cancel leaves the refund as a request; admins approve or reject it here (each with the password again).
// 예약금 · 입금 (office-money.tsx) and approved bank refunds waiting for the office's transfer show here too (M2.4).

import { router } from 'expo-router';
import { useState, type ReactNode } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';

import {
  adminBooking,
  adminCancelBooking,
  approveRefundRequest,
  completeBooking,
  getCancelPolicy,
  manualRefundAccount,
  markRefundTransferred,
  refundRequests,
  rejectRefundRequest,
  useApi,
  useSession,
  type Booking,
  type Json,
} from '@uzipsa/api';
import { seoulDate, v1Stage, visitLabel, STAGE_KEYS } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import {
  Icon,
  PrimaryButton,
  SecondaryButton,
  StatusPill,
  TextButton,
  Txt,
  light,
  radii,
  space,
  useToast,
} from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Loaded, Muted, str, toInt, useAdmin, useRun } from '../kit';
import { monthDay } from './content';
import { isAdmin } from '../nav';
import { OfficePanel } from './booking-office';
import { BookingSms } from './booking-sms';
import { FieldCard } from './field-card';
import { customerLine } from './inbox';
import { IntakeCard } from './intake-card';
import { OfficeMoney, type Office } from './office-money';

export type BookingAction = 'complete' | 'cancel';

/** Status actions V1 offers: complete a paid visit with no partner; cancel anything not finished. */
export function bookingActions(b: Pick<Booking, 'status' | 'pro_id'>): BookingAction[] {
  const out: BookingAction[] = [];
  if ((b.status === 1 || b.status === 2) && !b.pro_id) out.push('complete');
  if (b.status >= 0 && b.status <= 2) out.push('cancel');
  return out;
}

/** A payment's state: the server sends `status`; `state` is the older name. */
const paymentState = (p: Record<string, unknown>) => p.status ?? p.state;

/** Payment line: "결제 · 45,000원 · 환불됨". */
export function paymentLine(t: T, won: (n: number) => string, p: Record<string, unknown>): string {
  const kind = p.kind === 'balance' ? t('balance') : t('deposit');
  const st = paymentState(p);
  const state =
    st === 'refunded'
      ? t('cRefunded')
      : st === 'partially_refunded'
        ? t('cPartRefunded')
        : st === 'failed'
          ? t('cFailed')
          : st === 'paid'
            ? t('quotePaid')
            : str(st);
  return [kind, won(Number(p.amount ?? 0)), state].filter(Boolean).join(' · ');
}

/** Paid and not yet given back, tips aside: the most a cancel can refund (the server's own cap). */
export function refundable(payments: readonly Json[] = []): number {
  return payments.reduce<number>((sum, p) => {
    const st = paymentState(p);
    if ((st !== 'paid' && st !== 'partially_refunded') || p.kind === 'tip') return sum;
    return sum + Number(p.amount ?? 0) - Number(p.refunded ?? 0);
  }, 0);
}

export type RefundInput =
  { amount: number | null; error?: undefined } | { amount?: undefined; error: 'invalid' | 'over' };

/**
 * The refund box. Empty sends null, which the server takes as a full refund of what was paid. Anything else must be a
 * whole number from 0 to the paid amount: text that does not parse must never turn into null (a silent full refund).
 */
export function refundInput(text: string, paid: number): RefundInput {
  if (text.trim() === '') return { amount: null };
  const n = toInt(text);
  if (n === null || n < 0) return { error: 'invalid' };
  return n > paid ? { error: 'over' } : { amount: n };
}

/** Days from today (Seoul) to the visit day; negative once it has passed. */
export const daysBefore = (visit: string, today: string = seoulDate()) =>
  Math.round((Date.parse(`${visit}T00:00:00Z`) - Date.parse(`${today}T00:00:00Z`)) / 86_400_000);

/**
 * The refund the cancel policy gives (k07b, prefilled): the paid amount less the fee of the tier the visit falls in.
 * Null when it is the whole amount (the box stays empty: an empty box is the server's full refund, coupon included)
 * or when no tier applies.
 */
export function policyRefund(
  paid: number,
  days: number,
  tiers: readonly { min_days: number; percent: number | null }[],
) {
  const tier = [...tiers].sort((x, y) => y.min_days - x.min_days).find((x) => days >= x.min_days);
  if (!tier || tier.percent === null || tier.percent <= 0) return null;
  return paid - Math.floor((paid * Math.min(tier.percent, 100)) / 100);
}

export function BookingDetail({ id, onBack }: { id: string; onBack: () => void }) {
  const { t } = useT();
  const detail = useAdmin(['booking', id], (api) => adminBooking(api, id));
  return (
    <ScrollView contentContainerStyle={s.body}>
      <View style={s.end}>
        <TextButton label={t('cCalBack')} onPress={onBack} />
      </View>
      <Loaded query={detail}>{(d) => <Facts d={d} />}</Loaded>
    </ScrollView>
  );
}

/** One fact row of the detail: a 120-wide label, the value beside it. */
function Kv({ label, children }: { label: string; children: ReactNode }) {
  return (
    <View style={s.kv}>
      <Txt style={s.kvLabel} color={light.inkSoft}>
        {label}
      </Txt>
      <View style={s.grow}>{typeof children === 'string' ? <Txt>{children}</Txt> : children}</View>
    </View>
  );
}

/** "BK2611-00165 · 주방 청소 · 11월 27일 (금) 오전 8시": the line the k07a and k07b dialogs open with. */
const summaryLine = (b: Booking, name: string, lang: 'ko' | 'en') =>
  `${b.number} · ${name} · ${visitLabel(b.visit_date, b.start_hour, lang)}`;

function Facts({ d }: { d: Awaited<ReturnType<typeof adminBooking>> }) {
  const { t, service, won, lang } = useT();
  const b = d.booking;
  const stage = v1Stage(b);
  const address = (b.address ?? {}) as Record<string, unknown>;
  const notes = (b.visit_notes ?? {}) as Record<string, unknown>;
  const noteText = str(notes.text ?? notes.note);
  const pyeong = Number(address.pyeong ?? address.area_pyeong);
  const where = [
    `${str(address.road_address)} ${str(address.detail)}`.trim(),
    pyeong > 0 ? t('v9Pyeong', { n: pyeong }) : '',
  ]
    .filter(Boolean)
    .join(' · ');
  const who = [customerLine(t, d.customer.name, d.customer.phone), str(d.customer.email)].filter(Boolean).join(' · ');
  const amount = b.paid_amount ?? b.final_price;
  const paidAt = (d.payments ?? []).map((p) => str(p.paid_at ?? p.created_at)).find(Boolean);
  const payNote = [
    paidAt && (stage === 'paid' || stage === 'done') ? t('v9PaidOn', { date: monthDay(paidAt, lang) }) : '',
    b.discount ? `(${t('v9CouponOff', { amount: won(b.discount) })})` : '',
  ]
    .filter(Boolean)
    .join(' ');
  const svcName = `${service(b.service_code)}`;
  return (
    <View style={s.facts}>
      <View style={[s.head, s.ruled]}>
        <Icon id={`svc_${b.service_code}`} size={40} />
        <View style={s.grow}>
          <Txt variant="title">{`${b.number} · ${svcName}`}</Txt>
          <Txt variant="small" color={light.inkMuted}>
            {visitLabel(b.visit_date, b.start_hour, lang)}
          </Txt>
        </View>
        <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
      </View>
      <View style={[s.kvBlock, s.ruled]}>
        <Kv label={t('cCustomer')}>{who || '-'}</Kv>
        <Kv label={t('visitAddress')}>{where || '-'}</Kv>
        <Kv label={t('v9Payment')}>
          <View style={s.payRow}>
            <Txt weight="700">{amount != null ? won(amount) : '-'}</Txt>
            {payNote ? <Txt>{`· ${payNote}`}</Txt> : null}
          </View>
          {(d.payments ?? []).map((p, i) => (
            <Txt key={i} variant="small" color={light.inkMuted}>
              {paymentLine(t, won, p)}
            </Txt>
          ))}
        </Kv>
        {noteText ? <Kv label={t('visitNotes')}>{noteText}</Kv> : null}
      </View>
      {stage === 'consult' || stage === 'requested' ? (
        <View style={[s.section, s.ruled]}>
          <Txt variant="titleSmall" weight="700">
            {t('cChangeStatus')}
          </Txt>
          <Muted>{t('cPayInChatHint')}</Muted>
        </View>
      ) : null}
      <Actions b={b} paid={refundable(d.payments)} name={svcName} />
      {b.thread_id ? (
        <View style={s.start}>
          <TextButton
            label={t('v9OpenChat')}
            onPress={() => router.push(`/inbox?thread=${encodeURIComponent(b.thread_id as string)}`)}
          />
        </View>
      ) : null}
      <OfficeMoney b={b} office={d.office as Office | undefined} />
      <RefundRequests bookingId={b.id} />
      <IntakeCard bookingId={b.id} />
      <FieldCard bookingId={b.id} />
      <BookingSms bookingId={b.id} />
      {/* Last on the page: it loads after the booking, so nothing below it can be pushed down. */}
      <OfficePanel bookingId={b.id} />
    </View>
  );
}

function Actions({ b, paid, name }: { b: Booking; paid: number; name: string }) {
  const { t, won, lang } = useT();
  const api = useApi();
  const toast = useToast();
  const { role } = useSession();
  // Only an admin refunds; anyone else's cancel asks an admin for the refund.
  const queued = !isAdmin(role);
  const cancelLabel = queued ? 'cCancelRefundRequest' : 'cCancelRefund';
  const { run, busy } = useRun();
  const policy = useAdmin(['cancel-policy'], getCancelPolicy);
  const [ask, setAsk] = useState<BookingAction | null>(null);
  const [refund, setRefund] = useState('');
  const actions = bookingActions(b);
  if (actions.length === 0) return null;
  const tiers = ((policy.data?.policy as Json | undefined)?.tiers ?? []) as {
    min_days: number;
    percent: number | null;
  }[];
  const days = daysBefore(b.visit_date);
  const tier = [...tiers].sort((x, y) => y.min_days - x.min_days).find((x) => days >= x.min_days);
  const refundCheck = refundInput(refund, paid);
  const openCancel = () => {
    const due = policyRefund(paid, days, tiers);
    setRefund(due === null ? '' : String(due));
    setAsk('cancel');
  };
  const confirm = async () => {
    const ok =
      ask === 'complete'
        ? await run(() => completeBooking(api, b.id), { done: 'cDone' })
        : refundCheck.error
          ? undefined
          : await cancel();
    if (ok !== undefined) setAsk(null);
  };
  const cancel = async () => {
    if (refundCheck.error) return undefined;
    const amount = refundCheck.amount;
    const out = await run(() => adminCancelBooking(api, b.id, amount));
    if (out !== undefined) toast(t(out?.refund_request_id ? 'cRefundQueued' : 'cDone'));
    return out;
  };
  const policyText =
    tier === undefined
      ? '-'
      : tier.percent === 0 || tier.percent === null
        ? t('v9PolicyFree', { days: tier.min_days })
        : tier.min_days === 0
          ? `${t('v9Tier0')} · ${t('v9ColFee')} ${tier.percent}%`
          : t('v9PolicyFee', { days: tier.min_days, percent: tier.percent });
  return (
    <View style={[s.section, s.ruled]}>
      <Txt variant="titleSmall" weight="700">
        {t('cChangeStatus')}
      </Txt>
      <View style={s.actions}>
        {actions.includes('complete') ? (
          <PrimaryButton label={t('cMarkDone')} onPress={() => setAsk('complete')} />
        ) : null}
        {actions.includes('cancel') ? <DangerOutline label={t(cancelLabel)} onPress={openCancel} /> : null}
      </View>
      {actions.includes('complete') ? <Muted>{t('v9AutoDoneNote')}</Muted> : null}
      <GlassDialog
        visible={ask !== null}
        title={ask === 'complete' ? t('v9DoneAsk') : t(cancelLabel)}
        body={summaryLine(b, name, lang)}
        confirmDisabled={ask === 'cancel' && !!refundCheck.error}
        confirmLabel={ask === 'complete' ? t('cMarkDone') : queued ? t(cancelLabel) : t('v9CancelAndRefund')}
        cancelLabel={t('close')}
        busy={busy}
        onCancel={() => setAsk(null)}
        onConfirm={() => void confirm()}
      >
        {ask === 'complete' ? <Muted>{t('v9DoneNote')}</Muted> : null}
        {ask === 'cancel' ? (
          <>
            <View style={[s.kvBlock, s.ruledBoth]}>
              <Kv label={t('v9PaidAmount')}>
                <Txt weight="700">{won(paid)}</Txt>
              </Kv>
              {b.discount ? <Kv label={t('v9Coupon')}>{t('v9CouponBack', { amount: won(b.discount) })}</Kv> : null}
              <Kv label={t('cTabCancelPolicy')}>{policyText}</Kv>
            </View>
            <LabeledField
              label={t('v9RefundAmount')}
              value={refund}
              onChangeText={setRefund}
              placeholder={won(paid)}
              keyboardType="number-pad"
              hint={t('v9RefundPrefill')}
            />
            {refundCheck.error ? (
              <Txt color={light.danger}>
                {refundCheck.error === 'over' ? t('cRefundOver', { amount: won(paid) }) : t('cRefundInvalid')}
              </Txt>
            ) : null}
            {queued ? <Muted>{t('cCancelRefundAskQueued', { amount: won(refundCheck.amount ?? paid) })}</Muted> : null}
          </>
        ) : null}
      </GlassDialog>
    </View>
  );
}

/** 취소 · 환불: a secondary button with danger text (design btn-secondary danger). */
function DangerOutline({ label, onPress }: { label: string; onPress: () => void }) {
  return (
    <Pressable
      accessibilityRole="button"
      onPress={onPress}
      style={({ pressed }) => [s.danger, pressed ? s.pressed : null]}
    >
      <Txt variant="label" color={light.danger}>
        {label}
      </Txt>
    </Pressable>
  );
}

/** An approved bank refund the office has not recorded as sent yet. */
export const awaitsTransfer = (r: Record<string, unknown>) =>
  r.manual === true && r.state === 'approved' && r.transferred_at == null;

/**
 * Pending refund requests on this booking, for admins: approve (the password again, then the refund) or reject
 * (confirmed, the password again). A bank refund (`manual`) is approved by an admin other than the one who asked;
 * once approved, its account is shown (the password again, audited) for the office's transfer.
 */
function RefundRequests({ bookingId }: { bookingId: string }) {
  const { t, won } = useT();
  const api = useApi();
  const { role } = useSession();
  const { run, busy } = useRun();
  const [rejecting, setRejecting] = useState<string | null>(null);
  const [account, setAccount] = useState<string | null>(null);
  const q = useAdmin(['refund-requests', bookingId], (a) => refundRequests(a, bookingId), isAdmin(role));
  const items = q.data?.items ?? [];
  const pending = items.filter((r) => r.state === 'pending');
  const toTransfer = items.filter(awaitsTransfer);
  if (pending.length === 0 && toTransfer.length === 0) return null;
  const line = (r: Record<string, unknown>) =>
    t(r.manual === true ? 'cManualRefundLine' : 'cRefundRequestLine', {
      name: str(r.requested_by_name) || '-',
      amount: r.amount == null ? t('cRefundRequestAll') : won(Number(r.amount)),
    });
  const reveal = async (requestId: string) => {
    const out = await run(() => manualRefundAccount(api, requestId));
    if (out) setAccount(t('cManualRefundAccountLine', { bank: out.bank, account: out.account, holder: out.holder }));
  };
  return (
    <Card title={t('cRefundRequestTitle')}>
      {toTransfer.map((r) => (
        <View key={str(r.id)} style={s.facts}>
          <Txt>{line(r)}</Txt>
          <View style={s.actions}>
            <SecondaryButton label={t('cManualRefundAccount')} onPress={() => void reveal(str(r.id))} disabled={busy} />
            <SecondaryButton
              label={t('cRefundTransferred')}
              onPress={() => void run(() => markRefundTransferred(api, str(r.id)), { done: 'cRefundTransferredDone' })}
              disabled={busy}
            />
          </View>
        </View>
      ))}
      <GlassDialog
        visible={account !== null}
        title={t('cManualRefundAccount')}
        confirmLabel={t('ok')}
        cancelLabel={t('cancel')}
        onCancel={() => setAccount(null)}
        onConfirm={() => setAccount(null)}
      >
        <Txt selectable>{account ?? ''}</Txt>
      </GlassDialog>
      {pending.map((r) => (
        <View key={str(r.id)} style={s.facts}>
          <Txt>{line(r)}</Txt>
          <View style={s.actions}>
            <SecondaryButton
              label={t('cRefundApprove')}
              onPress={() => void run(() => approveRefundRequest(api, str(r.id)), { done: 'cRefundApproved' })}
              disabled={busy}
            />
            <TextButton label={t('cRefundReject')} color={light.danger} onPress={() => setRejecting(str(r.id))} />
          </View>
        </View>
      ))}
      <GlassDialog
        visible={rejecting !== null}
        title={t('cRefundReject')}
        body={t('cRefundRejectAsk')}
        confirmLabel={t('cRefundReject')}
        danger
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setRejecting(null)}
        onConfirm={() =>
          void run(() => rejectRefundRequest(api, rejecting ?? ''), { done: 'cRefundRejected' }).then((out) => {
            if (out !== undefined) setRejecting(null);
          })
        }
      />
    </Card>
  );
}

const s = StyleSheet.create({
  body: { paddingTop: space.lg, paddingHorizontal: 28, paddingBottom: space.xxl, gap: 0 },
  end: { alignSelf: 'flex-end' },
  start: { alignSelf: 'flex-start', paddingTop: space.md },
  grow: { flex: 1, minWidth: 0 },
  facts: { gap: space.sm },
  head: { flexDirection: 'row', alignItems: 'center', gap: 14, paddingBottom: space.lg },
  ruled: { borderBottomWidth: 1, borderBottomColor: light.line },
  ruledBoth: { borderTopWidth: 1, borderTopColor: light.line, borderBottomWidth: 1, borderBottomColor: light.line },
  kvBlock: { gap: space.md, paddingVertical: space.lg },
  kv: { flexDirection: 'row', gap: space.sm },
  kvLabel: { width: 120 },
  payRow: { flexDirection: 'row', flexWrap: 'wrap', gap: space.xs },
  section: { gap: 10, paddingVertical: space.lg },
  actions: { flexDirection: 'row', gap: space.md, flexWrap: 'wrap', alignItems: 'center' },
  danger: {
    minHeight: 52,
    paddingHorizontal: space.xxl,
    borderRadius: radii.input,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
    alignItems: 'center',
    justifyContent: 'center',
  },
  pressed: { backgroundColor: light.surfaceHigh },
});

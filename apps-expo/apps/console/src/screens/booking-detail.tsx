// 예약 상세 (k07): facts, payments, visit notes, and in V1 only two status actions: 완료 처리 (paid, no partner) and
// 취소 · 환불 (status 0..2, idempotent; an empty refund box refunds everything paid, a typed amount at most that). Done or cancelled bookings get no action block.
// A consultant's cancel leaves the refund as a request; admins approve or reject it here (each with the password again).
// 예약금 · 입금 (office-money.tsx) and approved bank refunds waiting for the office's transfer show here too (M2.4).

import { router } from 'expo-router';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import {
  adminBooking,
  adminCancelBooking,
  approveRefundRequest,
  completeBooking,
  manualRefundAccount,
  markRefundTransferred,
  refundRequests,
  rejectRefundRequest,
  useApi,
  useSession,
  type Booking,
  type Json,
} from '@uzipsa/api';
import { v1Stage, visitLabel, STAGE_KEYS } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { InfoRow, SecondaryButton, StatusPill, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Loaded, Muted, str, toInt, useAdmin, useRun } from '../kit';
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

export function BookingDetail({ id, onBack }: { id: string; onBack: () => void }) {
  const { t } = useT();
  const detail = useAdmin(['booking', id], (api) => adminBooking(api, id));
  return (
    <ScrollView contentContainerStyle={s.body}>
      <View style={s.top}>
        <Txt variant="title" accessibilityRole="header" style={s.grow}>
          {t('detailTitle')}
        </Txt>
        <TextButton label={t('cCalBack')} onPress={onBack} />
      </View>
      <Loaded query={detail}>{(d) => <Facts d={d} />}</Loaded>
    </ScrollView>
  );
}

function Facts({ d }: { d: Awaited<ReturnType<typeof adminBooking>> }) {
  const { t, service, won, lang } = useT();
  const b = d.booking;
  const stage = v1Stage(b);
  const address = (b.address ?? {}) as Record<string, unknown>;
  const notes = (b.visit_notes ?? {}) as Record<string, unknown>;
  const noteText = str(notes.text ?? notes.note);
  return (
    <View style={s.facts}>
      <View style={s.top}>
        <Txt variant="titleSmall" weight="700" style={s.grow}>{`${b.number} · ${service(b.service_code)}`}</Txt>
        <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
      </View>
      <InfoRow label={t('quoteVisit')} value={visitLabel(b.visit_date, b.start_hour, lang)} />
      <InfoRow label={t('cCustomer')} value={customerLine(t, d.customer.name, d.customer.phone)} />
      <InfoRow label={t('visitAddress')} value={`${str(address.road_address)} ${str(address.detail)}`.trim() || '-'} />
      {b.final_price != null ? <InfoRow label={t('total')} value={won(b.final_price)} strong /> : null}
      <Card title={t('cPayments')}>
        {(d.payments ?? []).length === 0 ? <Muted>{t('emptyList')}</Muted> : null}
        {(d.payments ?? []).map((p, i) => (
          <Txt key={i}>{paymentLine(t, won, p)}</Txt>
        ))}
      </Card>
      {noteText ? (
        <Card title={t('visitNotes')}>
          <Txt>{noteText}</Txt>
        </Card>
      ) : null}
      {stage === 'consult' || stage === 'requested' ? <Muted>{t('cPayInChatHint')}</Muted> : null}
      <Actions b={b} paid={refundable(d.payments)} />
      <OfficeMoney b={b} office={d.office as Office | undefined} />
      <RefundRequests bookingId={b.id} />
      <IntakeCard bookingId={b.id} />
      <FieldCard bookingId={b.id} />
      <BookingSms bookingId={b.id} />
      {b.thread_id ? (
        <TextButton
          label={t('cInbox')}
          onPress={() => router.push(`/inbox?thread=${encodeURIComponent(b.thread_id as string)}`)}
        />
      ) : null}
      {/* Last on the page: it loads after the booking, so nothing below it can be pushed down. */}
      <OfficePanel bookingId={b.id} />
    </View>
  );
}

function Actions({ b, paid }: { b: Booking; paid: number }) {
  const { t, won } = useT();
  const api = useApi();
  const toast = useToast();
  const { role } = useSession();
  // Only an admin refunds; anyone else's cancel asks an admin for the refund.
  const queued = !isAdmin(role);
  const cancelLabel = queued ? 'cCancelRefundRequest' : 'cCancelRefund';
  const { run, busy } = useRun();
  const [ask, setAsk] = useState<BookingAction | null>(null);
  const [refund, setRefund] = useState('');
  const actions = bookingActions(b);
  if (actions.length === 0) return null;
  const refundCheck = refundInput(refund, paid);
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
  return (
    <Card title={t('cChangeStatus')}>
      <View style={s.actions}>
        {actions.includes('complete') ? (
          <SecondaryButton label={t('cMarkDone')} onPress={() => setAsk('complete')} />
        ) : null}
        {actions.includes('cancel') ? (
          <SecondaryButton label={t(cancelLabel)} onPress={() => setAsk('cancel')} />
        ) : null}
      </View>
      <GlassDialog
        visible={ask !== null}
        title={t(ask === 'complete' ? 'cMarkDone' : cancelLabel)}
        body={
          ask === 'complete'
            ? t('cMarkDoneAsk')
            : refundCheck.error
              ? undefined
              : t(queued ? 'cCancelRefundAskQueued' : 'cCancelRefundAsk', { amount: won(refundCheck.amount ?? paid) })
        }
        confirmDisabled={ask === 'cancel' && !!refundCheck.error}
        confirmLabel={t(ask === 'complete' ? 'cMarkDone' : cancelLabel)}
        danger={ask !== 'complete'}
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setAsk(null)}
        onConfirm={() => void confirm()}
      >
        {ask === 'cancel' ? (
          <>
            <LabeledField
              label={t('cRefundAmount')}
              value={refund}
              onChangeText={setRefund}
              keyboardType="number-pad"
              hint={t('cRefundEmptyFull', { amount: won(paid) })}
            />
            {refundCheck.error ? (
              <Txt color={light.danger}>
                {refundCheck.error === 'over' ? t('cRefundOver', { amount: won(paid) }) : t('cRefundInvalid')}
              </Txt>
            ) : null}
          </>
        ) : null}
      </GlassDialog>
    </Card>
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
  body: { padding: space.lg, gap: space.md },
  top: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  grow: { flex: 1 },
  facts: { gap: space.sm },
  actions: { flexDirection: 'row', gap: space.sm, flexWrap: 'wrap' },
});

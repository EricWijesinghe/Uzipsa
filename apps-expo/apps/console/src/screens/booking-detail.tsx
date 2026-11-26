// 예약 상세 (k07): facts, payments, visit notes, and in V1 only two status actions: 완료 처리 (paid, no partner) and
// 취소 · 환불 (status 0..2, optional refund amount, idempotent). Done or cancelled bookings get no action block.

import { router } from 'expo-router';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { adminBooking, adminCancelBooking, completeBooking, useApi, type Booking } from '@uzipsa/api';
import { dateLabel, hourLabel, v1Stage, STAGE_KEYS } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { ConfirmDialog, InfoRow, SecondaryButton, StatusPill, TextButton, Txt, space } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, str, toInt, useAdmin, useRun } from '../kit';
import { customerLine } from './inbox';

export type BookingAction = 'complete' | 'cancel';

/** Status actions V1 offers: complete a paid visit with no partner; cancel anything not finished. */
export function bookingActions(b: Pick<Booking, 'status' | 'pro_id'>): BookingAction[] {
  const out: BookingAction[] = [];
  if ((b.status === 1 || b.status === 2) && !b.pro_id) out.push('complete');
  if (b.status >= 0 && b.status <= 2) out.push('cancel');
  return out;
}

/** Payment line: "결제 · 45,000원 · 환불됨". */
export function paymentLine(t: T, won: (n: number) => string, p: Record<string, unknown>): string {
  const kind = p.kind === 'balance' ? t('balance') : t('deposit');
  const state =
    p.state === 'refunded'
      ? t('cRefunded')
      : p.state === 'partially_refunded'
        ? t('cPartRefunded')
        : p.state === 'failed'
          ? t('cFailed')
          : p.state === 'paid'
            ? t('quotePaid')
            : str(p.state);
  return [kind, won(Number(p.amount ?? 0)), state].filter(Boolean).join(' · ');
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
      <InfoRow label={t('quoteVisit')} value={`${dateLabel(b.visit_date, lang)} ${hourLabel(b.start_hour, lang)}`} />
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
      <Actions b={b} />
      {b.thread_id ? (
        <TextButton
          label={t('cInbox')}
          onPress={() => router.push(`/inbox?thread=${encodeURIComponent(b.thread_id as string)}`)}
        />
      ) : null}
    </View>
  );
}

function Actions({ b }: { b: Booking }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [ask, setAsk] = useState<BookingAction | null>(null);
  const [refund, setRefund] = useState('');
  const actions = bookingActions(b);
  if (actions.length === 0) return null;
  const confirm = async () => {
    const ok =
      ask === 'complete'
        ? await run(() => completeBooking(api, b.id), { done: 'cDone' })
        : await run(() => adminCancelBooking(api, b.id, refund.trim() === '' ? null : toInt(refund)), {
            done: 'cDone',
          });
    if (ok !== undefined) setAsk(null);
  };
  return (
    <Card title={t('cChangeStatus')}>
      <View style={s.actions}>
        {actions.includes('complete') ? (
          <SecondaryButton label={t('cMarkDone')} onPress={() => setAsk('complete')} />
        ) : null}
        {actions.includes('cancel') ? (
          <SecondaryButton label={t('cCancelRefund')} onPress={() => setAsk('cancel')} />
        ) : null}
      </View>
      <ConfirmDialog
        visible={ask !== null}
        title={t(ask === 'complete' ? 'cMarkDone' : 'cCancelRefund')}
        body={ask === 'complete' ? t('cMarkDoneAsk') : undefined}
        confirmLabel={t(ask === 'complete' ? 'cMarkDone' : 'cCancelRefund')}
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setAsk(null)}
        onConfirm={() => void confirm()}
      >
        {ask === 'cancel' ? (
          <LabeledField label={t('cRefundAmount')} value={refund} onChangeText={setRefund} keyboardType="number-pad" />
        ) : null}
      </ConfirmDialog>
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

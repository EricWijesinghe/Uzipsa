// 문자 보내기 on the booking screen (M2.3): pick a text, read exactly what will go (live values, the server's preview),
// send it. Below, what this customer was sent and whether it went. Hidden while customer texts are off and none was sent.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { bookingSms, previewBookingSms, sendBookingSms, useApi, type Json } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, Txt, light, space } from '@uzipsa/ui';

import { Card, Muted, auditStamp, str, useAdmin, useRun } from '../kit';

/** The office text kinds' names, here and on the admin 문자 화면 (sms.tsx). */
export const SMS_LABELS: Record<string, MessageKey> = {
  deposit_guide: 'smsKindDepositGuide',
  intake_request: 'smsKindIntakeRequest',
  visit_guide: 'smsKindVisitGuide',
  clean_info: 'smsKindCleanInfo',
  inspection_request: 'smsKindInspectionRequest',
  balance_request: 'smsKindBalanceRequest',
  complete: 'smsKindComplete',
  addon_promo: 'smsKindAddonPromo',
};

const STATUS: Record<string, MessageKey> = {
  sent: 'smsStatusSent',
  pending: 'smsStatusPending',
  failed: 'smsStatusFailed',
};

export function BookingSms({ bookingId }: { bookingId: string }) {
  const { t, lang } = useT();
  const log = useAdmin(['booking-sms', bookingId], (a) => bookingSms(a, bookingId));
  const items = log.data?.items ?? [];
  if (!log.data?.enabled && items.length === 0) return null;
  return (
    <>
      {log.data?.enabled ? <Sender bookingId={bookingId} /> : null}
      <Card title={t('smsLogTitle')}>
        {items.length === 0 ? <Muted>{t('smsLogEmpty')}</Muted> : null}
        {items.map((m: Json) => (
          <View key={str(m.id)} style={s.row}>
            <Txt variant="label" color={light.inkSoft}>
              {[
                t(SMS_LABELS[str(m.kind)] ?? 'smsSendTitle'),
                t(STATUS[str(m.status)] ?? 'smsStatusPending'),
                auditStamp(str(m.at), lang === 'en' ? 'en' : 'ko'),
                str(m.sent_by_name),
              ]
                .filter(Boolean)
                .join(' · ')}
            </Txt>
            <Txt numberOfLines={4}>{str(m.body)}</Txt>
          </View>
        ))}
      </Card>
    </>
  );
}

function Sender({ bookingId }: { bookingId: string }) {
  const { t, lang, error } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [kind, setKind] = useState<string | null>(null);
  const preview = useAdmin(
    ['booking-sms', bookingId, 'preview', kind],
    (a) => previewBookingSms(a, bookingId, kind ?? ''),
    kind !== null,
  );
  const held = str(preview.data?.throttled_until);
  const body = str(preview.data?.body);
  return (
    <Card title={t('smsSendTitle')}>
      <Muted>{t('smsSendHint')}</Muted>
      <FilterChips
        inset={0}
        wrap
        options={Object.entries(SMS_LABELS).map(([key, label]) => ({ key, label: t(label) }))}
        value={kind ?? ''}
        onChange={setKind}
      />
      {preview.error ? <Muted>{error(preview.error)}</Muted> : null}
      {kind && body ? (
        <View style={s.preview}>
          <Txt>{body}</Txt>
        </View>
      ) : null}
      {held ? <Muted>{t('smsHeldUntil', { time: auditStamp(held, lang === 'en' ? 'en' : 'ko') })}</Muted> : null}
      {kind && body && !held ? (
        <PrimaryButton
          compact
          label={t('smsSend')}
          disabled={busy}
          onPress={() => void run(() => sendBookingSms(api, bookingId, kind), { done: 'smsSent' })}
        />
      ) : null}
    </Card>
  );
}

const s = StyleSheet.create({
  row: {
    gap: space.xs,
    paddingVertical: space.xs,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  preview: { padding: space.md, backgroundColor: light.surfaceHigh, borderRadius: 10 },
});

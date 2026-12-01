// 현장 진행 on the booking screen (M3.4): what the team leader did on site, 방문 안내, 추가금, 잔금 request, before/after
// photos with counts, the customer's 검수 사인 and the leader's settle of the job. Admins correct the 추가금 here.
// Hidden while the server's feature.team_app is off (the field call answers 404).

import { Image } from 'expo-image';
import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { bookingField, correctExtra, useApi, useSession, type FieldSettlement, type FieldState } from '@uzipsa/api';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { InfoRow, TextButton, Txt, light, radii, space } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Muted, toInt, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';
import { auditStamp } from './audit';

const KIND: Record<FieldSettlement['settle_kind'], MessageKey> = {
  leader_collected: 'fldKindLeader',
  office_collected: 'fldKindOffice',
  toss: 'fldKindToss',
};

/** "팀장 수금 · 12월 1일 14:05" for a sent 잔금 request, else "아직 보내지 않았어요". */
export function balanceLine(
  t: T,
  f: Pick<FieldState, 'balance_requested_at' | 'balance_collect'>,
  stamp: (iso: string) => string,
) {
  if (!f.balance_requested_at) return t('fldNotSent');
  const who = f.balance_collect === 'office' ? t('fldCollectOffice') : t('fldCollectLeader');
  return `${who} · ${stamp(f.balance_requested_at)}`;
}

/** The correction form: a whole amount in range and a reason when there is an amount, else null. */
export function extraBody(amount: string, note: string): { amount: number; note: string } | null {
  const n = toInt(amount);
  if (n === null || n < 0 || n > 5_000_000) return null;
  if (n > 0 && !note.trim()) return null;
  return { amount: n, note: note.trim() };
}

export function FieldCard({ bookingId }: { bookingId: string }) {
  const { t, won, lang } = useT();
  const field = useAdmin(['field', bookingId], (a) => bookingField(a, bookingId));
  const f = field.data;
  if (!f) return null;
  const stamp = (iso: string) => auditStamp(iso, lang === 'en' ? 'en' : 'ko');
  const extra = f.extra_amount > 0 ? `${won(f.extra_amount)}${f.extra_note ? ` · ${f.extra_note}` : ''}` : won(0);
  return (
    <Card title={t('fldTitle')}>
      <InfoRow
        label={t('fldVisitGuide')}
        value={f.visit_guide_sent_at ? stamp(f.visit_guide_sent_at) : t('fldNotSent')}
      />
      <View style={s.line}>
        <View style={s.grow}>
          <InfoRow label={t('fldExtra')} value={extra} />
        </View>
        <ExtraFix bookingId={bookingId} f={f} />
      </View>
      <InfoRow label={t('fldBalance')} value={balanceLine(t, f, stamp)} />
      <Photos f={f} />
      <Inspection f={f} stamp={stamp} />
      <Settle st={f.settlement} />
    </Card>
  );
}

function Photos({ f }: { f: FieldState }) {
  const { t } = useT();
  const all = [...f.photos.before, ...f.photos.after];
  return (
    <View style={s.block}>
      <InfoRow label={t('fldPhotos')} value={t('fldPhotoCounts', f.photo_counts)} />
      {all.length > 0 ? (
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={s.thumbs}>
          {all.map((uri, i) => (
            <Image
              key={uri}
              source={{ uri }}
              style={s.thumb}
              contentFit="cover"
              transition={240}
              accessibilityLabel={`${i < f.photos.before.length ? t('fldBefore') : t('fldAfter')} ${i + 1}`}
            />
          ))}
        </ScrollView>
      ) : null}
    </View>
  );
}

function Inspection({ f, stamp }: { f: FieldState; stamp: (iso: string) => string }) {
  const { t } = useT();
  const sign = f.inspection;
  if (!sign) return <InfoRow label={t('fldInspection')} value={t('fldNoSign')} />;
  return (
    <View style={s.block}>
      <InfoRow
        label={t('fldInspection')}
        value={[sign.signer_name, stamp(sign.signed_at)].filter(Boolean).join(' · ')}
      />
      <Image
        source={{ uri: sign.photo }}
        style={s.sign}
        contentFit="contain"
        transition={240}
        accessibilityLabel={t('fldInspection')}
      />
      <Muted>{sign.notice}</Muted>
    </View>
  );
}

function Settle({ st }: { st: FieldSettlement | null }) {
  const { t, won } = useT();
  if (!st?.settled_at) return <InfoRow label={t('fldSettle')} value={t('fldSettleNone')} />;
  return (
    <View style={s.block}>
      <InfoRow
        label={t('fldSettle')}
        value={`${t(KIND[st.settle_kind])}${st.approved_at ? ` · ${t('fldApproved')}` : ''}`}
      />
      <InfoRow label={t('fldNet')} value={won(st.net)} />
      {st.collected > 0 ? <InfoRow label={t('fldCollected')} value={won(st.collected)} /> : null}
      {st.office_due > 0 ? <InfoRow label={t('fldOfficeDue')} value={won(st.office_due)} /> : null}
      {st.expense_amount > 0 ? (
        <InfoRow label={t('fldExpense')} value={`${won(st.expense_amount)} · ${st.expense_note ?? ''}`} />
      ) : null}
    </View>
  );
}

function ExtraFix({ bookingId, f }: { bookingId: string; f: FieldState }) {
  const { t } = useT();
  const api = useApi();
  const { role } = useSession();
  const { run, busy } = useRun();
  const [open, setOpen] = useState(false);
  const [amount, setAmount] = useState(String(f.extra_amount));
  const [note, setNote] = useState(f.extra_note ?? '');
  if (!isAdmin(role) || f.settlement?.approved_at) return null;
  const body = extraBody(amount, note);
  const save = async () => {
    if (!body) return;
    const out = await run(() => correctExtra(api, bookingId, body.amount, body.note), { done: 'fldExtraFixed' });
    if (out !== undefined) setOpen(false);
  };
  return (
    <>
      <TextButton label={t('fldExtraFix')} onPress={() => setOpen(true)} />
      <GlassDialog
        visible={open}
        title={t('fldExtraFix')}
        confirmLabel={t('save')}
        cancelLabel={t('cancel')}
        confirmDisabled={!body}
        busy={busy}
        onCancel={() => setOpen(false)}
        onConfirm={() => void save()}
      >
        <LabeledField label={t('fldExtraAmount')} value={amount} onChangeText={setAmount} keyboardType="number-pad" />
        <LabeledField label={t('fldExtraNote')} value={note} onChangeText={setNote} maxLength={200} />
        {amount.trim() && !body ? <Txt color={light.danger}>{t('fldExtraInvalid')}</Txt> : null}
      </GlassDialog>
    </>
  );
}

const s = StyleSheet.create({
  line: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  grow: { flex: 1 },
  block: { gap: space.xs },
  thumbs: { gap: space.sm, paddingVertical: space.xs },
  thumb: { width: 88, height: 88, borderRadius: radii.tile, backgroundColor: light.surfaceHigh },
  sign: {
    width: '100%',
    height: 140,
    borderRadius: radii.tile,
    backgroundColor: light.surface,
    borderWidth: 1,
    borderColor: light.line,
  },
});

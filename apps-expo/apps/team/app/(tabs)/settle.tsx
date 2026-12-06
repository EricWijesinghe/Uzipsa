import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { settleDay, submitSettle, useApi, type Collect, type SettleDay, type SettleRow } from '@uzipsa/api';
import { addDays, dateLabel, hourLabel, seoulDate } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import {
  EmptyState,
  ErrorRetry,
  Field,
  FilterChips,
  InfoRow,
  light,
  SecondaryButton,
  space,
  StatusPill,
} from '@uzipsa/ui';
import { GlassDialog, stagger } from '@uzipsa/ui/src/glass';

import { settleDraft, settleItems, settleKey, type DraftRow } from '../../src/field';
import { BigButton, Busy, Card, FadeIn, T, TeamScreen } from '../../src/kit';

/**
 * 정산: at the end of the day the leader says for each finished job who took the 잔금, the leader (kept, owed to the
 * office) or the office, and what they spent. The office confirms the day; until then it can be sent again.
 */
export default function Settle() {
  const api = useApi();
  const { t, lang, error } = useT();
  const [day, setDay] = useState(seoulDate());
  const q = useQuery({ queryKey: settleKey(day), queryFn: () => settleDay(api, day) });
  const today = seoulDate();
  return (
    <TeamScreen title={t('tmTabSettle')} onRefresh={() => void q.refetch()} refreshing={q.isRefetching}>
      {/* The day on its own line, the two buttons under it: "Today · Sun, Dec 6" never squeezes between them. */}
      <T weight="700" accessibilityRole="header" style={s.day}>
        {day === today ? `${t('tmToday')} · ${dateLabel(day, lang)}` : dateLabel(day, lang)}
      </T>
      <View style={s.row}>
        <SecondaryButton label={t('tmPrevDay')} onPress={() => setDay(addDays(day, -1))} />
        {day >= today ? null : <SecondaryButton label={t('tmNextDay')} onPress={() => setDay(addDays(day, 1))} />}
      </View>
      {q.isPending ? (
        <Busy />
      ) : q.isError ? (
        <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />
      ) : q.data.items.length === 0 ? (
        <EmptyState message={t('fldEmpty')} />
      ) : (
        <Form key={`${day}-${q.dataUpdatedAt}`} day={q.data} />
      )}
    </TeamScreen>
  );
}

function Form({ day }: { day: SettleDay }) {
  const api = useApi();
  const qc = useQueryClient();
  const { t, won, error } = useT();
  const [draft, setDraft] = useState(() => settleDraft(day.items));
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  // Sending the day's money is one-off: it asks first, like every other one-off action.
  const [asking, setAsking] = useState(false);
  const edit = (id: string, patch: Partial<DraftRow>) =>
    setDraft((d) => ({ ...d, [id]: { ...(d[id] ?? { collect: 'office', expense: '', note: '' }), ...patch } }));
  /** The items to send, or null after showing what to fix (checked before the confirm, so it never asks in vain). */
  const checked = () => {
    const built = settleItems(day.items, draft);
    if (!('items' in built)) {
      const row = day.items.find((r) => r.booking_id === built.bookingId);
      const key =
        built.problem === 'expense'
          ? 'tmSettleExpenseBad'
          : built.problem === 'note'
            ? 'tmSettleNoteBad'
            : 'err_nothing_to_collect';
      setProblem(`${row?.number ?? ''} · ${t(key)}`);
      return null;
    }
    setProblem(null);
    return built.items;
  };
  const send = async () => {
    const items = checked();
    if (!items) return;
    setBusy(true);
    setProblem(null);
    try {
      qc.setQueryData(settleKey(day.date), await submitSettle(api, day.date, items));
    } catch (e) {
      setProblem(error(e));
    } finally {
      setBusy(false);
    }
  };
  const open = day.items.some((r) => !r.approved_at && !r.in_payout);
  return (
    <FadeIn style={s.stack}>
      {day.approved ? (
        <Card>
          <T color={light.inkSoft}>{t('tmSettleApproved')}</T>
        </Card>
      ) : null}
      {day.items.map((r, i) => (
        <FadeIn key={r.booking_id} delay={Math.min(i, stagger.max) * stagger.step}>
          <Row r={r} d={draft[r.booking_id]} onEdit={(p) => edit(r.booking_id, p)} />
        </FadeIn>
      ))}
      <Card>
        <InfoRow label={t('fldCollected')} value={won(day.totals.collected)} />
        <InfoRow label={t('fldOfficeDue')} value={won(day.totals.office_due)} strong />
        <InfoRow label={t('fldExpense')} value={won(day.totals.expense)} />
        <InfoRow label={t('fldPayout')} value={won(day.totals.payout)} />
      </Card>
      {problem ? <T color={light.danger}>{problem}</T> : null}
      {open ? <BigButton label={t('tmSettleSend')} onPress={() => setAsking(checked() !== null)} busy={busy} /> : null}
      <GlassDialog
        visible={asking}
        title={t('tmSettleSend')}
        body={t('tmSettleSendAsk')}
        confirmLabel={t('tmSettleSend')}
        cancelLabel={t('tmCancel')}
        onCancel={() => setAsking(false)}
        onConfirm={() => {
          setAsking(false);
          void send();
        }}
      />
    </FadeIn>
  );
}

function Row({ r, d, onEdit }: { r: SettleRow; d: DraftRow | undefined; onEdit: (p: Partial<DraftRow>) => void }) {
  const { t, won, lang } = useT();
  const locked = !!r.approved_at || r.in_payout;
  return (
    <Card>
      <View style={s.row}>
        <T variant="titleSmall" weight="700">{`${hourLabel(r.start_hour, lang)} · ${r.number}`}</T>
        {r.settled_at ? (
          <StatusPill
            tone={r.approved_at ? 'done' : 'paid'}
            label={r.approved_at ? t('fldApproved') : t('tmSettled')}
          />
        ) : null}
      </View>
      <T color={light.inkSoft}>{t('tmSettleOwed', { amount: won(r.owed) })}</T>
      {locked || !d ? (
        <T>{r.settle_kind === 'leader_collected' ? t('fldKindLeader') : t('fldKindOffice')}</T>
      ) : (
        <>
          <FilterChips
            inset={0}
            options={[
              { key: 'leader' as Collect, label: t('fldCollectLeader') },
              { key: 'office' as Collect, label: t('fldCollectOffice') },
            ]}
            value={d.collect}
            onChange={(collect) => onEdit({ collect })}
          />
          <Field
            value={d.expense}
            onChangeText={(expense) => onEdit({ expense })}
            keyboardType="number-pad"
            placeholder={t('tmSettleExpense')}
            accessibilityLabel={`${r.number} ${t('tmSettleExpense')}`}
          />
          <Field
            value={d.note}
            onChangeText={(note) => onEdit({ note })}
            placeholder={t('tmSettleNote')}
            accessibilityLabel={`${r.number} ${t('tmSettleNote')}`}
            maxLength={200}
          />
        </>
      )}
      {r.settled_at ? <T color={light.inkSoft}>{`${t('fldNet')} ${won(r.net)}`}</T> : null}
    </Card>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.lg },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.sm },
  day: { textAlign: 'center' },
});

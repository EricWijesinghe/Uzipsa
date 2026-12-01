// 팀장 정산 (M3.4): one day's settles of the DODA team leaders. Per job: who took the 잔금 (the leader, kept as a
// receivable and never paid out, or the office), the leader's 지출, and per leader the day's totals. An admin confirms a
// day (password again), which locks it for the leader, or reopens a confirmed day that has not been paid out.
// Listed only while feature.team_app is on (the server answers 404 off).

import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import {
  approveFieldSettle,
  fieldSettles,
  isApiError,
  undoFieldSettle,
  useApi,
  useSession,
  type LeaderDay,
  type SettleRow,
} from '@uzipsa/api';
import { hourLabel, seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, InfoRow, SecondaryButton, StatusPill, Txt, light, space } from '@uzipsa/ui';

import { Card, Loaded, Muted, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';
import { DayBar } from './assign';

const KIND: Record<SettleRow['settle_kind'], MessageKey> = {
  leader_collected: 'fldKindLeader',
  office_collected: 'fldKindOffice',
  toss: 'fldKindToss',
};

/** What an admin may do with a leader's day: confirm settled rows, or reopen confirmed ones not yet paid out. */
export function dayActions(d: Pick<LeaderDay, 'items'>): { approve: boolean; undo: boolean } {
  return {
    approve: d.items.some((r) => r.settled_at && !r.approved_at),
    undo: d.items.some((r) => r.approved_at && !r.in_payout && r.state !== 'paid'),
  };
}

export default function FieldSettleScreen() {
  const { t } = useT();
  const [day, setDay] = useState(seoulDate());
  const list = useAdmin(['field-settles', day], (api) => fieldSettles(api, day));
  if (list.isError && isApiError(list.error) && list.error.status === 404) {
    return <EmptyState art message={t('fldOff')} />;
  }
  return (
    <View style={s.page}>
      <DayBar day={day} onDay={setDay} />
      <Loaded query={list}>
        {(d) =>
          d.leaders.length === 0 ? (
            <EmptyState message={t('fldEmpty')} />
          ) : (
            <ScrollView contentContainerStyle={s.body}>
              {d.leaders.map((l) => (
                <Leader key={l.pro_id} l={l} day={day} />
              ))}
            </ScrollView>
          )
        }
      </Loaded>
    </View>
  );
}

function Leader({ l, day }: { l: LeaderDay; day: string }) {
  const { t, won } = useT();
  const api = useApi();
  const { role } = useSession();
  const { run, busy } = useRun();
  const can = dayActions(l);
  const done = l.approved > 0 && l.approved === l.items.length;
  return (
    <Card
      title={l.name || '—'}
      right={
        <StatusPill
          tone={done ? 'done' : l.settled === l.items.length ? 'paid' : 'consult'}
          label={done ? t('fldApproved') : t('fldSettledCount', { settled: l.settled, total: l.items.length })}
        />
      }
    >
      {l.items.map((r) => (
        <Row key={r.booking_id} r={r} />
      ))}
      <View style={s.totals}>
        <InfoRow label={t('fldCollected')} value={won(l.totals.collected)} />
        <InfoRow label={t('fldOfficeDue')} value={won(l.totals.office_due)} strong />
        <InfoRow label={t('fldExpense')} value={won(l.totals.expense)} />
        <InfoRow label={t('fldPayout')} value={won(l.totals.payout)} />
      </View>
      {isAdmin(role) && (can.approve || can.undo) ? (
        <View style={s.actions}>
          {can.approve ? (
            <SecondaryButton
              label={t('fldApprove')}
              disabled={busy}
              onPress={() => void run(() => approveFieldSettle(api, l.pro_id, day), { done: 'fldApproveDone' })}
            />
          ) : null}
          {can.undo ? (
            <SecondaryButton
              label={t('fldUndo')}
              disabled={busy}
              onPress={() => void run(() => undoFieldSettle(api, l.pro_id, day), { done: 'fldUndoDone' })}
            />
          ) : null}
        </View>
      ) : null}
    </Card>
  );
}

function Row({ r }: { r: SettleRow }) {
  const { t, won, lang } = useT();
  const head = [r.number, hourLabel(r.start_hour, lang), r.settled_at ? t(KIND[r.settle_kind]) : t('fldSettleNone')];
  const money = [
    `${t('fldNet')} ${won(r.net)}`,
    r.collected > 0 ? `${t('fldCollected')} ${won(r.collected)}` : null,
    r.extra_amount > 0 ? `${t('fldExtra')} ${won(r.extra_amount)}` : null,
    r.expense_amount > 0 ? `${t('fldExpense')} ${won(r.expense_amount)} (${r.expense_note ?? ''})` : null,
  ];
  return (
    <View style={s.row}>
      <Txt weight="700">{head.join(' · ')}</Txt>
      <Muted>{money.filter(Boolean).join(' · ')}</Muted>
    </View>
  );
}

const s = StyleSheet.create({
  page: { flex: 1 },
  body: { padding: space.lg, gap: space.lg },
  row: {
    gap: space.xs,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  totals: { gap: space.xs, paddingTop: space.sm },
  actions: { flexDirection: 'row', gap: space.sm, flexWrap: 'wrap' },
});

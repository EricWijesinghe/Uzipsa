// 정산 · 지급 (M5.2a, admins; ported from the previous console): settlement lines by state with hold and release, and
// payouts with every step the previous console had: run payouts for a day, send through Toss, confirm a manual
// transfer (bank details on request, audited), check Toss, mark failed with a reason, retry, the payee's tax type and
// Toss seller registration. The developer alone may state an unanswered Toss send never left. Every money step asks
// for the password again (the server decides). Leader-kept cash (`offset`) is listed, never paid out.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  adminPayouts,
  adminSettlements,
  holdSettlement,
  isApiError,
  payoutAction,
  useApi,
  type Json,
  type PayoutAction,
} from '@uzipsa/api';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import {
  EmptyState,
  FilterChips,
  PrimaryButton,
  SecondaryButton,
  StatusPill,
  Txt,
  light,
  space,
  useToast,
  type StatusTone,
} from '@uzipsa/ui';

import { Card, Loaded, MoreButton, Muted, Reveal, Screen, str, useAdmin, useAdminPages, useRun } from '../kit';
import { PayoutDialogs, payoutNet, type PayoutDialog } from './payout-dialogs';

export const SETTLEMENT_STATES = ['waiting_balance', 'pending', 'offset', 'paid', 'held'] as const;
type SettlementState = (typeof SETTLEMENT_STATES)[number];

const SETTLEMENT_LABEL: Record<string, MessageKey> & Record<SettlementState, MessageKey> = {
  waiting_balance: 'pS_waiting_balance',
  pending: 'pS_pending',
  offset: 'pS_offset',
  paid: 'pS_paid',
  held: 'pS_held',
};
const SETTLEMENT_TONE: Record<string, StatusTone> = {
  waiting_balance: 'consult',
  pending: 'requested',
  offset: 'done',
  paid: 'paid',
  held: 'cancelled',
};
const KIND: Record<string, MessageKey> = {
  leader_collected: 'fldKindLeader',
  office_collected: 'fldKindOffice',
  toss: 'fldKindToss',
};
const PAYOUT_LABEL: Record<string, MessageKey> = {
  requested: 'poState_requested',
  sent: 'poState_sent',
  paid: 'poState_paid',
  failed: 'poState_failed',
};
const PAYOUT_TONE: Record<string, StatusTone> = {
  requested: 'consult',
  sent: 'requested',
  paid: 'paid',
  failed: 'cancelled',
};

/** Hold keeps a pending line out of the next run; a line already in a payout cannot move (the server says 409). */
export function holdAction(row: Json): 'hold' | 'release' | null {
  if (row.state === 'pending' && row.payout_id == null) return 'hold';
  return row.state === 'held' ? 'release' : null;
}

export type PayoutButton =
  'account' | 'confirm' | 'send' | 'sync' | 'checkToss' | 'notSent' | 'retry' | 'fail' | 'tax' | 'seller';

/**
 * The steps a payout offers, as the previous console offered them. A Toss send that ended without an answer is
 * ambiguous: the money may or may not have left, so a plain fail is replaced by asking Toss, and only after Toss could
 * not answer (`unreachable`) may the developer state it never left.
 */
export function payoutButtons(p: Json, o: { unreachable: boolean; developer: boolean }): PayoutButton[] {
  const state = str(p.state);
  const manual = p.provider === 'manual';
  const ambiguous = !manual && state === 'requested' && p.failure_reason != null;
  const out: PayoutButton[] = [];
  if (state === 'requested') out.push(...(manual ? (['account', 'confirm'] as const) : (['send'] as const)));
  if (state === 'sent') out.push('sync');
  if (ambiguous) out.push('checkToss');
  if (ambiguous && o.unreachable && o.developer) out.push('notSent');
  if (state === 'failed') out.push('retry');
  if (state === 'requested' && !ambiguous) out.push('fail');
  out.push('tax');
  if (!manual && (state === 'requested' || state === 'failed')) out.push('seller');
  return out;
}

const BUTTON_LABEL: Record<PayoutButton, MessageKey> = {
  account: 'poShowAccount',
  confirm: 'poConfirmPaid',
  send: 'poSend',
  sync: 'poSync',
  checkToss: 'poCheckToss',
  notSent: 'poNotSent',
  retry: 'poRetry',
  fail: 'poMarkFailed',
  tax: 'tTaxType',
  seller: 'poSellerAction',
};

/** "총액 · 원천징수 · 지급액 · 날짜 · 방식": the withholding is income plus local tax. */
export function payoutMoneyLine(t: T, won: (n: number) => string, p: Json): string {
  const withheld = Number(p.income_tax ?? 0) + Number(p.local_tax ?? 0);
  return [
    `${t('tGrossAmount')} ${won(Number(p.amount ?? 0))}`,
    `${t('tWithholdingLabel')} ${won(withheld)}`,
    `${t('tNetAmount')} ${won(payoutNet(p))}`,
    str(p.payout_date),
    t(p.provider === 'manual' ? 'poProviderManual' : 'poProviderToss'),
  ].join(' · ');
}

type Tab = 'settlements' | 'payouts';

export default function SettlementsScreen() {
  const { t } = useT();
  const [tab, setTab] = useState<Tab>('settlements');
  const [dialog, setDialog] = useState<PayoutDialog | null>(null);
  return (
    <Screen>
      <View style={s.bar}>
        <View style={s.grow}>
          <FilterChips
            wrap
            inset={0}
            value={tab}
            onChange={setTab}
            options={[
              { key: 'settlements', label: t('poTabSettlements') },
              { key: 'payouts', label: t('poTabPayouts') },
            ]}
          />
        </View>
        <PrimaryButton compact label={t('cRunPayouts')} onPress={() => setDialog({ kind: 'run' })} />
      </View>
      <Reveal key={tab} show>
        {tab === 'settlements' ? <Settlements /> : <Payouts open={setDialog} />}
      </Reveal>
      <PayoutDialogs dialog={dialog} onClose={() => setDialog(null)} onRan={() => setTab('payouts')} />
    </Screen>
  );
}

function Settlements() {
  const { t } = useT();
  const [state, setState] = useState<string>('all');
  const list = useAdmin(['settlements', state], (api) => adminSettlements(api, state === 'all' ? null : state));
  return (
    <Card>
      <FilterChips
        wrap
        inset={0}
        value={state}
        onChange={setState}
        options={[
          { key: 'all', label: t('cAllStatus') },
          ...SETTLEMENT_STATES.map((k) => ({ key: k, label: t(SETTLEMENT_LABEL[k]) })),
        ]}
      />
      <Loaded query={list}>
        {(rows) =>
          rows.length === 0 ? (
            <EmptyState message={t('stlEmpty')} />
          ) : (
            <>
              {rows.map((r) => (
                <SettlementRow key={str(r.id)} r={r} />
              ))}
            </>
          )
        }
      </Loaded>
    </Card>
  );
}

function SettlementRow({ r }: { r: Json }) {
  const { t, won } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const action = holdAction(r);
  const state = str(r.state);
  const kind = KIND[str(r.settle_kind)];
  const money = [
    `${t('cNet')} ${won(Number(r.net ?? 0))}`,
    str(r.payout_date) || '-',
    kind ? t(kind) : null,
    Number(r.office_due ?? 0) > 0 ? `${t('fldOfficeDue')} ${won(Number(r.office_due))}` : null,
    Number(r.expense_amount ?? 0) > 0 ? `${t('fldExpense')} ${won(Number(r.expense_amount))}` : null,
  ];
  return (
    <View style={s.row}>
      <View style={s.text}>
        <Txt weight="700">{`${str(r.team_name) || str(r.pro_name) || '-'} · ${str(r.number)}`}</Txt>
        <Muted>{money.filter(Boolean).join(' · ')}</Muted>
      </View>
      <StatusPill tone={SETTLEMENT_TONE[state] ?? 'consult'} label={t(SETTLEMENT_LABEL[state] ?? 'pS_held')} />
      {action ? (
        <SecondaryButton
          label={t(action === 'hold' ? 'cHold' : 'cRelease')}
          disabled={busy}
          onPress={() => void run(() => holdSettlement(api, str(r.id), action === 'hold'), { done: 'cDone' })}
        />
      ) : null}
    </View>
  );
}

function Payouts({ open }: { open: (d: PayoutDialog) => void }) {
  const { t } = useT();
  const pages = useAdminPages(['payouts'], (api, cursor) => adminPayouts(api, cursor));
  const developer = useAdmin(['features'], adminFeatures).data?.viewer_is_developer === true;
  // Payouts whose last Toss check could not reach Toss or found no record: only these offer the not-sent check.
  const [unreachable, setUnreachable] = useState<ReadonlySet<string>>(new Set());
  const mark = (id: string, on: boolean) =>
    setUnreachable((cur) => {
      const next = new Set(cur);
      if (on) next.add(id);
      else next.delete(id);
      return next;
    });
  return (
    <Card>
      <Loaded query={pages}>
        {() =>
          pages.rows.length === 0 ? (
            <EmptyState message={t('poNoPayouts')} />
          ) : (
            <>
              {pages.rows.map((p) => (
                <PayoutRow
                  key={str(p.id)}
                  p={p}
                  buttons={payoutButtons(p, { unreachable: unreachable.has(str(p.id)), developer })}
                  open={open}
                  mark={mark}
                />
              ))}
              <MoreButton pages={pages} />
            </>
          )
        }
      </Loaded>
    </Card>
  );
}

const STEP: Partial<Record<PayoutButton, PayoutAction>> = {
  confirm: 'confirm',
  send: 'send',
  sync: 'sync',
  retry: 'retry',
};
const DIALOG: Partial<Record<PayoutButton, 'fail' | 'account' | 'notSent' | 'tax' | 'seller'>> = {
  account: 'account',
  fail: 'fail',
  notSent: 'notSent',
  tax: 'tax',
  seller: 'seller',
};
const UNREACHABLE = ['provider_unreachable', 'provider_not_configured'];

function PayoutRow({
  p,
  buttons,
  open,
  mark,
}: {
  p: Json;
  buttons: PayoutButton[];
  open: (d: PayoutDialog) => void;
  mark: (id: string, on: boolean) => void;
}) {
  const { t, won } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const id = str(p.id);
  const state = str(p.state);
  // Asks Toss about an ambiguous send now. Still requested: Toss answered but does not list it, so the owner decides.
  const checkToss = async () => {
    const r = await run(() => payoutAction(api, id, 'sync'), {
      failure: (e) => {
        if (UNREACHABLE.some((code) => isApiError(e, code))) mark(id, true);
        return null;
      },
    });
    if (r === undefined) return;
    mark(id, r.state === 'requested');
    toast(t(r.state === 'requested' ? 'poCheckPending' : 'cDone'));
  };
  const press = (b: PayoutButton) => {
    const step = STEP[b];
    if (step) return void run(() => payoutAction(api, id, step), { done: 'cDone' });
    if (b === 'checkToss') return void checkToss();
    const kind = DIALOG[b];
    if (kind) open({ kind, payout: p });
  };
  const team = str(p.team_name) ? ` · ${str(p.team_name)}` : '';
  return (
    <View style={s.payout}>
      <View style={s.head}>
        <Txt weight="700" style={s.grow}>
          {`${str(p.pro_name)}${team} · ${str(p.bank)} ${str(p.account_last4)}`}
        </Txt>
        <StatusPill tone={PAYOUT_TONE[state] ?? 'consult'} label={t(PAYOUT_LABEL[state] ?? 'poState_failed')} />
      </View>
      <Muted>{payoutMoneyLine(t, won, p)}</Muted>
      {p.failure_reason != null ? (
        <Txt variant="small" color={light.danger}>
          {str(p.failure_reason)}
        </Txt>
      ) : null}
      <View style={s.actions}>
        {buttons.map((b) => (
          <SecondaryButton key={b} label={t(BUTTON_LABEL[b])} disabled={busy} onPress={() => press(b)} />
        ))}
      </View>
    </View>
  );
}

const s = StyleSheet.create({
  bar: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  grow: { flex: 1, minWidth: 0 },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    flexWrap: 'wrap',
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  text: { flex: 1, minWidth: 200, gap: space.xs },
  payout: {
    gap: space.xs,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  head: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  actions: { flexDirection: 'row', gap: space.sm, flexWrap: 'wrap', paddingTop: space.xs },
});

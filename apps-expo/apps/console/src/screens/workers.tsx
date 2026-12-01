// 작업자 (M3.3 worker pool, feature.team_app): the one DODA pool. Staff read it; the admin adds workers, sets each
// one's base day wage (a day offered to the worker carries it; the leader pays the crew) and removes workers. Below,
// the team leaders' asks for workers: a proposal of a named worker is approved as is, a plain ask with the workers
// the office picks; either can be declined. The server answers 404 while the switch is off.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  addPoolWorker,
  crewRequests,
  decideCrewRequest,
  isApiError,
  poolWorkers,
  removePoolWorker,
  setPoolWage,
  useApi,
  useSession,
  type CrewRequest,
  type PoolWorker,
} from '@uzipsa/api';
import { formatKoreanPhone } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { EmptyState, PrimaryButton, SecondaryButton, TextButton, Txt, space } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { isAdmin } from '../nav';
import { Card, LabeledField, Loaded, Muted, Screen, ToggleRow, toInt, useAdmin, useRun } from '../kit';

type Dialog =
  | { kind: 'add' }
  | { kind: 'wage'; worker: PoolWorker }
  | { kind: 'remove'; worker: PoolWorker }
  | { kind: 'pick'; ask: CrewRequest };

/** The typed wage: empty clears it, else whole won; null when it is not a number. */
export function wageInput(text: string): { ok: boolean; value: number | null } {
  if (!text.trim()) return { ok: true, value: null };
  const n = toInt(text);
  return n === null || n < 0 ? { ok: false, value: null } : { ok: true, value: n };
}

/** An ask is approved as is only when it names a worker; otherwise the office picks up to its headcount. */
export const needsPick = (ask: CrewRequest) => ask.member_id === null;

export default function WorkersScreen() {
  const { t } = useT();
  const { role } = useSession();
  const admin = isAdmin(role);
  const pool = useAdmin(['workers'], poolWorkers);
  const asks = useAdmin(['crew-requests', 'open'], (a) => crewRequests(a));
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const held = useHeld(dialog);
  if (pool.isError && isApiError(pool.error) && pool.error.status === 404) {
    return <EmptyState art message={t('wkOff')} />;
  }
  const close = () => setDialog(null);
  return (
    <Screen>
      <Card
        title={t('wkTitle')}
        right={
          admin ? <PrimaryButton compact label={t('wkAdd')} onPress={() => setDialog({ kind: 'add' })} /> : undefined
        }
      >
        <Muted>{t('wkHint')}</Muted>
        <Loaded query={pool}>
          {(d) =>
            d.workers.length === 0 ? (
              <Muted>{t('asgNoWorkers')}</Muted>
            ) : (
              <>
                {d.workers.map((w) => (
                  <WorkerRow key={w.id} worker={w} admin={admin} open={setDialog} />
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
      <Card title={t('wkAsksTitle')}>
        <Loaded query={asks}>
          {(d) =>
            d.requests.length === 0 ? (
              <Muted>{t('wkAsksEmpty')}</Muted>
            ) : (
              <>
                {d.requests.map((q) => (
                  <AskRow key={q.id} ask={q} open={setDialog} />
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
      {held?.kind === 'add' ? <AddDialog visible={dialog !== null} onClose={close} /> : null}
      {held?.kind === 'wage' ? <WageDialog visible={dialog !== null} worker={held.worker} onClose={close} /> : null}
      {held?.kind === 'remove' ? <RemoveDialog visible={dialog !== null} worker={held.worker} onClose={close} /> : null}
      {held?.kind === 'pick' ? (
        <PickDialog visible={dialog !== null} ask={held.ask} workers={pool.data?.workers ?? []} onClose={close} />
      ) : null}
    </Screen>
  );
}

function WorkerRow({ worker, admin, open }: { worker: PoolWorker; admin: boolean; open: (d: Dialog) => void }) {
  const { t, won } = useT();
  const wage = worker.base_day_wage === null ? t('wkNoWage') : t('wkWage', { amount: won(worker.base_day_wage) });
  return (
    <View style={s.row}>
      <View style={s.text}>
        <Txt weight="600">{worker.name}</Txt>
        <Muted>{`${formatKoreanPhone(worker.phone)} · ${wage}`}</Muted>
      </View>
      {admin ? (
        <>
          <SecondaryButton label={t('wkSetWage')} onPress={() => open({ kind: 'wage', worker })} />
          <TextButton label={t('wkRemove')} onPress={() => open({ kind: 'remove', worker })} />
        </>
      ) : null}
    </View>
  );
}

function AskRow({ ask, open }: { ask: CrewRequest; open: (d: Dialog) => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const who = ask.member_name ? t('wkAskWorker', { name: ask.member_name }) : t('wkAskCount', { count: ask.headcount });
  const approve = () =>
    needsPick(ask)
      ? open({ kind: 'pick', ask })
      : void run(() => decideCrewRequest(api, ask.id, true), { done: 'wkApproved' });
  const decline = () => void run(() => decideCrewRequest(api, ask.id, false), { done: 'wkDeclined' });
  return (
    <View style={s.row}>
      <View style={s.text}>
        <Txt weight="600">{t('wkAskLine', { date: ask.date, leader: ask.leader_name || '-', who })}</Txt>
        {ask.note ? <Muted>{ask.note}</Muted> : null}
      </View>
      <SecondaryButton label={t('wkApprove')} onPress={approve} disabled={busy} />
      <TextButton label={t('wkDecline')} onPress={decline} disabled={busy} />
    </View>
  );
}

function AddDialog({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [name, setName] = useState('');
  const [phone, setPhone] = useState('');
  const [wage, setWage] = useState('');
  const w = wageInput(wage);
  const ready = name.trim() !== '' && phone.trim() !== '' && w.ok;
  const save = async () => {
    const out = await run(() => addPoolWorker(api, name.trim(), phone.trim(), w.value), { done: 'wkAdded' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('wkAdd')}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      confirmDisabled={!ready}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void save()}
    >
      <LabeledField label={t('wkName')} value={name} onChangeText={setName} maxLength={40} />
      <LabeledField label={t('wkPhone')} value={phone} onChangeText={setPhone} keyboardType="phone-pad" />
      <LabeledField label={t('wkWageLabel')} value={wage} onChangeText={setWage} keyboardType="number-pad" />
    </GlassDialog>
  );
}

function WageDialog({ visible, worker, onClose }: { visible: boolean; worker: PoolWorker; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [wage, setWage] = useState(worker.base_day_wage === null ? '' : String(worker.base_day_wage));
  const w = wageInput(wage);
  const save = async () => {
    const out = await run(() => setPoolWage(api, worker.id, w.value), { done: 'cSaved' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('wkWageTitle', { name: worker.name })}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      confirmDisabled={!w.ok}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void save()}
    >
      <LabeledField
        label={t('wkWageLabel')}
        hint={t('wkWageHint')}
        value={wage}
        onChangeText={setWage}
        keyboardType="number-pad"
      />
    </GlassDialog>
  );
}

function RemoveDialog({ visible, worker, onClose }: { visible: boolean; worker: PoolWorker; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const remove = async () => {
    const out = await run(() => removePoolWorker(api, worker.id), { done: 'wkRemoved' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('wkRemoveTitle', { name: worker.name })}
      confirmLabel={t('wkRemove')}
      cancelLabel={t('cancel')}
      danger
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void remove()}
    >
      <Muted>{t('wkRemoveHint')}</Muted>
    </GlassDialog>
  );
}

function PickDialog({
  visible,
  ask,
  workers,
  onClose,
}: {
  visible: boolean;
  ask: CrewRequest;
  workers: readonly PoolWorker[];
  onClose: () => void;
}) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [picked, setPicked] = useState<readonly string[]>([]);
  const active = workers.filter((w) => w.status === 'active');
  const toggle = (id: string, on: boolean) =>
    setPicked((p) => (on ? (p.length < ask.headcount ? [...p, id] : p) : p.filter((x) => x !== id)));
  const save = async () => {
    const out = await run(() => decideCrewRequest(api, ask.id, true, picked), { done: 'wkApproved' });
    if (out !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('wkPickTitle', { count: ask.headcount })}
      confirmLabel={t('wkApprove')}
      cancelLabel={t('cancel')}
      confirmDisabled={picked.length === 0}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void save()}
    >
      {active.length === 0 ? <Muted>{t('asgNoWorkers')}</Muted> : null}
      {active.map((w) => (
        <ToggleRow key={w.id} label={w.name} value={picked.includes(w.id)} onChange={(on) => toggle(w.id, on)} />
      ))}
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center', gap: space.sm, flexWrap: 'wrap', paddingVertical: space.xs },
  text: { flex: 1, minWidth: 200, gap: space.xs },
});

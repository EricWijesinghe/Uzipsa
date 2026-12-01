// 상담 신청 (M2.6, feature.leads): the shared pool of website leads. Staff filter by status and owner, take a lead,
// move its status, keep a note, and hand curtain/blind and internet leads to the outside partner as a CSV (step-up).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminFeatures, exportLeads, leads, updateLead, useApi, useSession, type Json } from '@uzipsa/api';
import { formatKoreanPhone } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, SecondaryButton, TextButton, Txt, light, space } from '@uzipsa/ui';

import { saveBlob } from '../files';
import { Card, LabeledField, Loaded, Muted, Reveal, Screen, str, useAdmin, useRun } from '../kit';

export const LEAD_STATUSES = ['new', 'contacted', 'handed_off', 'converted', 'closed'] as const;
export type LeadStatus = (typeof LEAD_STATUSES)[number];
const STATUS_KEYS: Record<LeadStatus, MessageKey> = {
  new: 'ldStatusNew',
  contacted: 'ldStatusContacted',
  handed_off: 'ldStatusHandedOff',
  converted: 'ldStatusConverted',
  closed: 'ldStatusClosed',
};
const KIND_KEYS: Record<string, MessageKey> = {
  callback: 'ldKindCallback',
  text_estimate: 'ldKindTextEstimate',
  commercial: 'ldKindCommercial',
  blind: 'ldKindBlind',
  internet: 'ldKindInternet',
  survey: 'ldKindSurvey',
};
/** The kinds an outside partner takes over (plan Q4). */
const HANDOFF_KINDS = ['blind', 'internet'] as const;
type Owner = 'all' | 'me' | 'none';

/** "커튼·블라인드 · 24평 · 2026-12-24 · 견적 242,520원": the facts under a lead's name. */
export function leadLine(t: T, won: (n: number) => string, lead: Json): string {
  const p = (lead.payload ?? {}) as Json;
  const kind = KIND_KEYS[str(lead.kind)];
  return [
    kind ? t(kind) : str(lead.kind),
    p.area_pyeong ? t('ldPyeong', { n: Number(p.area_pyeong) }) : '',
    str(p.preferred_date),
    typeof lead.estimate === 'number' ? t('ldEstimate', { amount: won(lead.estimate) }) : '',
  ]
    .filter(Boolean)
    .join(' · ');
}

export default function LeadsScreen() {
  const { t } = useT();
  const features = useAdmin(['features'], adminFeatures).data;
  const [status, setStatus] = useState<LeadStatus | 'all'>('new');
  const [owner, setOwner] = useState<Owner>('all');
  const on = features?.features?.leads === true;
  const pool = useAdmin(
    ['leads', status, owner],
    (api) =>
      leads(api, { status: status === 'all' ? undefined : status, assigned: owner === 'all' ? undefined : owner }),
    on,
  );
  if (features && !on) {
    return (
      <Screen>
        <Muted>{t('ldOff')}</Muted>
      </Screen>
    );
  }
  return (
    <Screen>
      <FilterChips
        inset={0}
        options={[
          { key: 'all' as const, label: t('ldAll') },
          ...LEAD_STATUSES.map((k) => ({ key: k, label: t(STATUS_KEYS[k]) })),
        ]}
        value={status}
        onChange={setStatus}
      />
      <FilterChips
        inset={0}
        options={[
          { key: 'all' as Owner, label: t('ldAll') },
          { key: 'me' as Owner, label: t('ldMine') },
          { key: 'none' as Owner, label: t('ldUnassigned') },
        ]}
        value={owner}
        onChange={setOwner}
      />
      <Card>
        <Loaded query={pool}>
          {(d) =>
            d.items.length === 0 ? (
              <Muted>{t('ldEmpty')}</Muted>
            ) : (
              <>
                {d.items.map((lead) => (
                  <LeadRow key={str(lead.id)} lead={lead} />
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
      <HandOff />
    </Screen>
  );
}

function LeadRow({ lead }: { lead: Json }) {
  const { t, won } = useT();
  const api = useApi();
  const { subject } = useSession();
  const { run, busy } = useRun();
  const [note, setNote] = useState(str(lead.note));
  const id = str(lead.id);
  const mine = subject != null && str(lead.assigned_to) === subject;
  const save = (body: Parameters<typeof updateLead>[2]) =>
    void run(() => updateLead(api, id, body), { done: 'cSaved' });
  const message = str((lead.payload as Json | undefined)?.message);
  return (
    <View style={s.lead}>
      <Txt weight="700">{`${str(lead.name) || t('nameNone')} · ${formatKoreanPhone(str(lead.phone))}`}</Txt>
      <Muted>{leadLine(t, won, lead)}</Muted>
      {message ? <Txt>{message}</Txt> : null}
      {lead.assigned_name ? <Muted>{t('ldAssignee', { name: str(lead.assigned_name) })}</Muted> : null}
      <FilterChips
        inset={0}
        options={LEAD_STATUSES.map((k) => ({ key: k, label: t(STATUS_KEYS[k]) }))}
        value={str(lead.status) as LeadStatus}
        onChange={(st) => save({ status: st })}
      />
      <View style={s.buttons}>
        {mine ? (
          <TextButton label={t('ldRelease')} onPress={() => save({ assigned_to: '' })} />
        ) : (
          <SecondaryButton label={t('ldTake')} onPress={() => save({ assigned_to: 'me' })} disabled={busy} />
        )}
      </View>
      <LabeledField label={t('ldNote')} value={note} onChangeText={setNote} multiline maxLength={1000} />
      <Reveal show={note !== str(lead.note)}>
        <View style={s.buttons}>
          <SecondaryButton label={t('ldNoteSave')} onPress={() => save({ note })} disabled={busy} />
        </View>
      </Reveal>
    </View>
  );
}

function HandOff() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [kind, setKind] = useState<(typeof HANDOFF_KINDS)[number]>('blind');
  const download = async () => {
    const blob = await run(() => exportLeads(api, kind), { done: 'ldExported' });
    if (blob) saveBlob(blob, `leads-${kind}.csv`);
  };
  return (
    <Card title={t('ldExportTitle')}>
      <Muted>{t('ldExportHint')}</Muted>
      <FilterChips
        inset={0}
        options={HANDOFF_KINDS.map((k) => ({ key: k, label: t(KIND_KEYS[k] ?? 'ldKindBlind') }))}
        value={kind}
        onChange={setKind}
      />
      <View style={s.buttons}>
        <SecondaryButton label={t('ldExport')} onPress={() => void download()} disabled={busy} />
      </View>
    </Card>
  );
}

const s = StyleSheet.create({
  lead: {
    gap: space.xs,
    paddingVertical: space.md,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
});

// 기재사항 링크 (M2.2) on the booking detail: make, copy or turn off the customer's intake link and read what the
// customer sent. Hidden while feature.intake_link is off. The link URL holds the token and is shown only right after it
// is made; the door code never reaches the console here (only whether one is saved).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { bookingIntake, issueIntakeLink, revokeIntakeLink, useApi, type IntakeState } from '@uzipsa/api';
import { dateLabel, seoulDate, timeLabel, type DateLang } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { InfoRow, SecondaryButton, TextButton, light, space, useToast } from '@uzipsa/ui';
import { duration, enterStyle, GlassDialog, useGlass, usePresence } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Muted, str, useAdmin, useRun } from '../kit';

/** An instant in Korea: "12월 4일 (금) 오후 2:05". */
export const atLabel = (at: string, lang: DateLang) =>
  `${dateLabel(seoulDate(new Date(at)), lang)} ${timeLabel(at, lang)}`;

type Obj = Record<string, unknown>;
const obj = (v: unknown): Obj => (v && typeof v === 'object' ? (v as Obj) : {});

/** Label/value rows of a submission, skipping what the customer left out. */
export function intakeRows(t: T, lang: DateLang, d: IntakeState): [string, string][] {
  const rows: [string, string][] = [];
  const answers = obj(d.answers);
  const snap = obj(d.contract_snapshot);
  const contract = obj(snap.contract);
  if (d.area_pyeong != null) rows.push([t('itkArea'), t('itkAreaValue', { n: d.area_pyeong })]);
  if (d.house_state) rows.push([t('itkHouse'), t(`itkHouse_${d.house_state}` as MessageKey)]);
  if (d.time_slot) rows.push([t('itkSlot'), t(`itkSlot_${d.time_slot}` as MessageKey)]);
  if (answers.preferred_date) rows.push([t('itkPreferred'), dateLabel(str(answers.preferred_date), lang)]);
  if (d.depositor_name) rows.push([t('itkDepositor'), d.depositor_name]);
  if (d.entry_code_set) rows.push([t('itkEntry'), t('itkEntrySet')]);
  if (snap.pipa_agreed_at) rows.push([t('itkPipa'), atLabel(str(snap.pipa_agreed_at), lang)]);
  if (snap.contract_agreed_at) {
    rows.push([
      t('itkContract'),
      t('itkAgreedAt', { title: str(contract.title), date: atLabel(str(snap.contract_agreed_at), lang) }),
    ]);
  }
  return rows;
}

type Clipboard = { writeText?: (text: string) => Promise<void> };
const clipboard = (): Clipboard | undefined =>
  (globalThis as { navigator?: { clipboard?: Clipboard } }).navigator?.clipboard;

export function IntakeCard({ bookingId }: { bookingId: string }) {
  const { t, lang } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [url, setUrl] = useState<string | null>(null);
  const [revoking, setRevoking] = useState(false);
  const d = useAdmin(['intake', bookingId], (a) => bookingIntake(a, bookingId)).data;
  // The card fades in once its data is there instead of popping into the booking detail.
  const { reduceMotion } = useGlass();
  const { mounted, phase } = usePresence(d?.enabled === true, duration.reduced);
  if (!mounted || !d?.enabled) return null;
  const issue = () =>
    void run(() => issueIntakeLink(api, bookingId), { done: 'itkIssued' }).then((out) => {
      if (out) setUrl(out.url);
    });
  const copy = () => {
    const c = clipboard();
    if (url && c?.writeText) void c.writeText(url).then(() => toast(t('itkCopied')));
  };
  const answers = obj(d.answers);
  return (
    <View style={enterStyle(phase, { translateY: 8 }, reduceMotion, reduceMotion ? duration.reduced : duration.medium)}>
      <Card title={t('itkTitle')}>
        <Muted>
          {d.link_active && d.expires_at ? t('itkActive', { date: atLabel(d.expires_at, lang) }) : t('itkNoLink')}
        </Muted>
        {url ? (
          <View style={s.gap}>
            <LabeledField label={t('itkUrl')} value={url} editable={false} selectTextOnFocus hint={t('itkUrlHint')} />
            {clipboard()?.writeText ? <TextButton label={t('itkCopy')} onPress={copy} /> : null}
          </View>
        ) : null}
        <View style={s.actions}>
          {d.can_issue ? (
            <SecondaryButton label={d.link_active ? t('itkReissue') : t('itkIssue')} onPress={issue} disabled={busy} />
          ) : (
            <Muted>{t('itkClosed')}</Muted>
          )}
          {d.link_active ? (
            <TextButton label={t('itkRevoke')} color={light.danger} onPress={() => setRevoking(true)} />
          ) : null}
        </View>
        {d.submitted_at ? (
          <View style={s.gap}>
            <Muted>{t('itkSubmittedAt', { date: atLabel(d.submitted_at, lang) })}</Muted>
            {answers.address_unverified === true ? <Muted>{t('itkAddressUnverified')}</Muted> : null}
            {answers.juso_district_code ? (
              <Muted>{t('itkDistrictDiff', { code: str(answers.juso_district_code) })}</Muted>
            ) : null}
            {intakeRows(t, lang, d).map(([label, value]) => (
              <InfoRow key={label} label={label} value={value} />
            ))}
          </View>
        ) : (
          <Muted>{t('itkNotYet')}</Muted>
        )}
        <GlassDialog
          visible={revoking}
          title={t('itkRevoke')}
          body={t('itkRevokeAsk')}
          confirmLabel={t('itkRevoke')}
          danger
          cancelLabel={t('cancel')}
          busy={busy}
          onCancel={() => setRevoking(false)}
          onConfirm={() =>
            void run(() => revokeIntakeLink(api, bookingId), { done: 'itkRevoked' }).then(() => {
              setRevoking(false);
              setUrl(null);
            })
          }
        />
      </Card>
    </View>
  );
}

const s = StyleSheet.create({
  gap: { gap: space.sm },
  actions: { flexDirection: 'row', gap: space.sm, flexWrap: 'wrap', alignItems: 'center' },
});

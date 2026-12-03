// 시스템 전환 (developer, M7.5): one checklist per old company system (counselor, CLEANUS, brain): announce, freeze
// writes in the old system (the developer's own tick), the final import run after the freeze, the owner's sign-off of
// that run's report, then the flip of feature.cutover.<source>, which the server refuses until every step is done. Below,
// the old-domain 301 list, served by the edge after each system's flip for 12 months (feature.cutover_tools).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { useApi } from '@uzipsa/api';
import {
  cutover,
  flipCutover,
  putCutoverRedirects,
  redirectRows,
  redirectText,
  tickCutoverStep,
  type CutoverRow,
  type CutoverServed,
} from '@uzipsa/api/src/dev';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { CheckRow, PrimaryButton, SecondaryButton, Txt, light, space } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Screen, useAdmin, useRun } from '../../kit';
import { seoulStamp } from './server';

const SOURCE_LABEL: Record<string, MessageKey> = {
  counselor: 'cutSrc_counselor',
  cleanus: 'cutSrc_cleanus',
  brain: 'cutSrc_brain',
};

/** Each open step as its sentence (the server's refusal copy), in checklist order. */
const MISSING: Record<string, MessageKey> = {
  cutover_not_announced: 'err_cutover_not_announced',
  cutover_not_frozen: 'err_cutover_not_frozen',
  cutover_no_import_after_freeze: 'err_cutover_no_import_after_freeze',
  cutover_not_signed_off: 'err_cutover_not_signed_off',
};

/** The import and sign-off lines of one system's checklist. */
export function runLines(t: T, r: CutoverRow): string[] {
  const run = r.last_import;
  const signed = run !== null && r.signed?.batch_id === run.id;
  return [
    run?.committed_at ? t('cutLastRun', { when: seoulStamp(run.committed_at) }) : t('cutNoRun'),
    signed && r.signed
      ? t('cutSigned', { by: r.signed.by ?? '', when: seoulStamp(r.signed.at ?? '') })
      : t('cutUnsigned'),
  ];
}

/** One served redirect: where it goes and until when. */
export function servedLine(t: T, r: CutoverServed): string {
  const state =
    r.state === 'live'
      ? t('cutRedirLive', { until: seoulStamp(r.until ?? '').slice(0, 10) })
      : t(`cutRedir_${r.state}`);
  return `${r.host} → ${r.location} · ${state}`;
}

function SourceCard({ row }: { row: CutoverRow }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const tick = (step: 'announce' | 'freeze', done: boolean) =>
    void run(() => tickCutoverStep(api, row.source, step, done), { done: 'cSaved' });
  return (
    <Card title={t(SOURCE_LABEL[row.source] ?? 'cutTitle')}>
      <CheckRow label={t('cutAnnounce')} checked={row.announced_at !== null} onChange={(v) => tick('announce', v)} />
      <CheckRow
        label={t('cutFreeze')}
        note={row.frozen_at ? seoulStamp(row.frozen_at) : undefined}
        checked={row.frozen_at !== null}
        onChange={(v) => tick('freeze', v)}
      />
      {runLines(t, row).map((l) => (
        <Txt key={l} color={light.inkSoft}>
          {l}
        </Txt>
      ))}
      {row.on ? (
        <Txt>{t('cutFlipped', { when: seoulStamp(row.flipped_at ?? '') })}</Txt>
      ) : (
        <View style={st.block}>
          {row.missing.map((code) => (
            <Txt key={code} color={light.danger}>
              {MISSING[code] ? t(MISSING[code]) : code}
            </Txt>
          ))}
          <PrimaryButton
            label={t('cutFlip')}
            disabled={busy || row.missing.length > 0}
            onPress={() => void run(() => flipCutover(api, row.source), { done: 'cutFlipDone' })}
          />
        </View>
      )}
    </Card>
  );
}

function RedirectCard({ served, months }: { served: CutoverServed[]; months: number }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const saved = redirectText(served);
  // null: untouched, so the field follows the saved list after each save or refetch.
  const [draft, setDraft] = useState<string | null>(null);
  const text = draft ?? saved;
  const rows = redirectRows(text);
  return (
    <Card title={t('cutRedirTitle')}>
      <Muted>{t('cutRedirHint', { months })}</Muted>
      <LabeledField
        label={t('cutRedirField')}
        value={text}
        onChangeText={setDraft}
        multiline
        autoCapitalize="none"
        autoCorrect={false}
        hint={typeof rows === 'number' ? t('cutRedirBad', { n: rows }) : undefined}
      />
      <SecondaryButton
        label={t('save')}
        disabled={busy || typeof rows === 'number' || text === saved}
        onPress={() =>
          typeof rows !== 'number' &&
          void run(() => putCutoverRedirects(api, rows), { done: 'cSaved' }).then((out) => out && setDraft(null))
        }
      />
      {served.map((r) => (
        <Txt key={r.host} color={r.state === 'live' ? light.ink : light.inkSoft}>
          {servedLine(t, r)}
        </Txt>
      ))}
    </Card>
  );
}

export default function CutoverScreen() {
  const query = useAdmin(['cutover'], cutover);
  return (
    <Screen>
      <Loaded query={query}>
        {(d) => (
          <>
            {d.sources.map((r) => (
              <SourceCard key={r.source} row={r} />
            ))}
            <RedirectCard served={d.redirects} months={d.keep_months} />
          </>
        )}
      </Loaded>
    </Screen>
  );
}

const st = StyleSheet.create({ block: { gap: space.sm, marginTop: space.sm } });

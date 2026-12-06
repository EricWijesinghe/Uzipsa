// 전환 보고서 승인 (admin, M7.5, feature.cutover_tools): before an old company system is switched over, the owner reads
// the reconciliation report of its final import run and signs exactly that run (step-up; the server keeps an audit
// row). A newer run or a revert voids the sign-off; the developer's flip waits for it.

import { useApi, cutoverSignOffs, signOffCutover, type CutoverSignOffRow } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { PrimaryButton, Txt, light } from '@uzipsa/ui';

import { auditStamp, Card, Loaded, Muted, Screen, useAdmin, useRun } from '../kit';

const SOURCE_LABEL: Record<string, MessageKey> = {
  counselor: 'cutSrc_counselor',
  cleanus: 'cutSrc_cleanus',
  brain: 'cutSrc_brain',
};

/** Whether the newest run is the one already signed. */
export const signedCurrent = (r: CutoverSignOffRow) =>
  r.last_import !== null && r.signed?.batch_id === r.last_import.id;

function SignOffCard({ row }: { row: CutoverSignOffRow }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const stamp = (iso: string | null) => auditStamp(iso ?? '', lang === 'en' ? 'en' : 'ko');
  const last = row.last_import;
  return (
    <Card title={t(SOURCE_LABEL[row.source] ?? 'cutSignTitle')}>
      {last === null ? (
        <Muted>{t('cutNoRun')}</Muted>
      ) : (
        <>
          <Txt color={light.inkSoft}>{t('cutLastRun', { when: stamp(last.committed_at) })}</Txt>
          {/* The server writes the summary in Korean only: English shows the hash and the run, not Korean text. */}
          {last.summary_ko && lang === 'ko' ? <Txt>{last.summary_ko}</Txt> : null}
          <Muted>{t('cutHash', { hash: (last.report_hash ?? '').slice(0, 12) })}</Muted>
          {signedCurrent(row) && row.signed ? (
            <Txt>{t('cutSigned', { by: row.signed.by ?? '', when: stamp(row.signed.at) })}</Txt>
          ) : (
            <PrimaryButton
              label={t('cutSignBtn')}
              disabled={busy || !last.report_hash}
              onPress={() =>
                void run(() => signOffCutover(api, row.source, last.id, last.report_hash ?? ''), {
                  done: 'cutSignDone',
                })
              }
            />
          )}
        </>
      )}
    </Card>
  );
}

export default function CutoverSignOffScreen() {
  const query = useAdmin(['cutover-sign-off'], cutoverSignOffs);
  return (
    <Screen>
      <Loaded query={query}>{(d) => d.sources.map((r) => <SignOffCard key={r.source} row={r} />)}</Loaded>
    </Screen>
  );
}

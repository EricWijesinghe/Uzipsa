// 접근 점검 (M10.5, feature.access_review): every account below the viewer with its sign-in state, a CSV of it
// (step-up), and a preview of who the daily stale-accounts job would switch off. The server lists only accounts
// strictly below the caller; the developer's preview is the switch's self-test.

import { useState } from 'react';

import { accessReview, exportAccessReview, stalePreview, useApi, type AccessRow, type StalePreview } from '@uzipsa/api';
import type { DateLang } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { InfoRow, SecondaryButton } from '@uzipsa/ui';

import { saveBlob } from '../files';
import { Card, LabeledField, Loaded, Muted, toInt, useAdmin, useRun } from '../kit';
import { atLabel } from './intake-card';

/** "상담원 · 패스키 1개 · 기기 2대 · 마지막 로그인 …": one row's state in reading order. */
export function accessRowLine(t: T, r: AccessRow, lang: DateLang): string {
  const role =
    r.kind === 'team'
      ? t(r.role === 'owner' ? 'arTeamLeader' : 'arTeamMember')
      : t(r.rank === 'admin' ? 'cRoleAdmin' : 'cRoleConsultant');
  const factors = r.factors
    ? [r.factors.totp ? t('mfTotp') : '', r.factors.passkeys > 0 ? t('arPasskeys', { n: r.factors.passkeys }) : '']
        .filter(Boolean)
        .join(' + ') || t('arPasswordOnly')
    : '';
  return [
    role,
    r.active ? '' : t(r.disabled_reason === 'stale' ? 'arAutoOff' : 'cStaffInactive'),
    factors,
    r.must_change ? t('accMustChange') : '',
    t('arDevices', { n: r.devices }),
    r.last_login_at ? t('accLastLogin', { when: atLabel(r.last_login_at, lang) }) : t('accNeverSignedIn'),
  ]
    .filter(Boolean)
    .join(' · ');
}

export function AccessReviewView() {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const review = useAdmin(['access-review'], accessReview);
  const download = async () => {
    const blob = await run(() => exportAccessReview(api), { done: 'arExported' });
    if (blob) saveBlob(blob, 'access-review.csv');
  };
  return (
    <>
      <Card
        title={t('arTitle')}
        right={<SecondaryButton label={t('clExport')} onPress={() => void download()} disabled={busy} />}
      >
        <Loaded query={review}>
          {(d) => (
            <>
              {d.accounts.map((r) => (
                <InfoRow
                  key={`${r.kind}:${r.id}`}
                  label={r.name || (r.email ?? '')}
                  value={accessRowLine(t, r, lang)}
                />
              ))}
            </>
          )}
        </Loaded>
      </Card>
      <StaleCard />
    </>
  );
}

function StaleCard() {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [days, setDays] = useState('');
  const [preview, setPreview] = useState<StalePreview | null>(null);
  const look = async () => {
    const n = days.trim() === '' ? undefined : (toInt(days) ?? undefined);
    const out = await run(() => stalePreview(api, n));
    if (out) setPreview(out);
  };
  return (
    <Card title={t('arStaleTitle')}>
      <Muted>{t('arStaleBody')}</Muted>
      <LabeledField label={t('arStaleDays')} value={days} onChangeText={setDays} keyboardType="number-pad" />
      <SecondaryButton label={t('arStalePreview')} onPress={() => void look()} disabled={busy} />
      {preview ? (
        <>
          <Muted>{preview.running ? t('arStaleRunning', { days: preview.days }) : t('arStaleIdle')}</Muted>
          <Muted>
            {preview.accounts.length === 0 ? t('arStaleNone') : t('arStaleWould', { n: preview.accounts.length })}
          </Muted>
          {preview.accounts.map((a) => (
            <InfoRow
              key={a.id}
              label={a.name}
              value={[
                t(a.role === 'admin' ? 'cRoleAdmin' : 'cRoleConsultant'),
                a.last_active_at ? t('arLastActive', { when: atLabel(a.last_active_at, lang) }) : '',
              ]
                .filter(Boolean)
                .join(' · ')}
            />
          ))}
        </>
      ) : null}
    </Card>
  );
}

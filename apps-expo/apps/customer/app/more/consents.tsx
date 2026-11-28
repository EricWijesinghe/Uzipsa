import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';

import {
  getConsents,
  putConsents,
  SIGNUP_CONSENT_KINDS,
  SIGNUP_CONSENT_VERSION,
  SIGNUP_REQUIRED,
  useApi,
  type ConsentKind,
} from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { CheckRow, PrimaryButton, Txt, light, useToast } from '@uzipsa/ui';

import { Loading, Screen } from '../../src/screen';

const TITLE: Record<ConsentKind, MessageKey> = {
  terms: 'pvTerms',
  privacy: 'pvPrivacy',
  overseas_transfer: 'pvOverseas',
  marketing: 'pvMarketing',
};
const NOTE: Partial<Record<ConsentKind, MessageKey>> = {
  overseas_transfer: 'sgOverseasNote',
  marketing: 'pvMarketingHint',
};

/** 동의 관리 and re-consent: required consents stay on; the optional ones can be turned off at any time. */
export default function Consents() {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const consents = useQuery({ queryKey: ['consents'], queryFn: () => getConsents(api) });
  const [changed, setChanged] = useState<Partial<Record<ConsentKind, boolean>>>({});
  const [busy, setBusy] = useState(false);
  const granted = (k: ConsentKind) =>
    SIGNUP_REQUIRED.includes(k) || (changed[k] ?? consents.data?.items.find((i) => i.kind === k)?.granted ?? false);

  const save = async () => {
    setBusy(true);
    try {
      await putConsents(
        api,
        SIGNUP_CONSENT_KINDS.map((kind) => ({ kind, granted: granted(kind), version: SIGNUP_CONSENT_VERSION })),
      );
      setChanged({});
      await queryClient.invalidateQueries({ queryKey: ['consents'] });
      toast(t('pvSaved'));
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Screen
      title={t('pvManage')}
      footer={
        <PrimaryButton
          label={t('save')}
          busy={busy}
          disabled={Object.keys(changed).length === 0 && !consents.data?.reconsent_required}
          onPress={() => void save()}
        />
      }
    >
      {consents.data === undefined ? <Loading error={consents.error} onRetry={() => void consents.refetch()} /> : null}
      {consents.data?.reconsent_required ? <Txt color={light.brand}>{t('pvReconsent')}</Txt> : null}
      {consents.data
        ? SIGNUP_CONSENT_KINDS.map((k) => {
            const required = SIGNUP_REQUIRED.includes(k);
            const note = NOTE[k];
            return (
              <CheckRow
                key={k}
                label={t(TITLE[k])}
                note={note ? t(note) : undefined}
                tag={required ? t('required') : t('pvOptional')}
                checked={granted(k)}
                onChange={(v) => (required ? undefined : setChanged((c) => ({ ...c, [k]: v })))}
              />
            );
          })
        : null}
    </Screen>
  );
}

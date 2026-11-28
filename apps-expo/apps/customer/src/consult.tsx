import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';

import { getMe, queryKeys, requestConsultation, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ConfirmDialog, PrimaryButton, useToast } from '@uzipsa/ui';

import { consultDraft, setDraft, useDraft } from './draft';

/**
 * The last step's button (c11): asks once, then sends the request without payment (`consult: true`) and opens the
 * done screen (c12) in place of the flow. A nameless account gives its name first.
 */
export function ConsultButton({ label }: { label?: string }) {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const draft = useDraft();
  const body = consultDraft(draft);
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);

  const send = async () => {
    if (!body) return;
    setBusy(true);
    try {
      const me = await queryClient.fetchQuery({ queryKey: queryKeys.me, queryFn: () => getMe(api) });
      if (!me.name?.trim()) {
        setAsking(false);
        router.push({ pathname: '/sign-in', params: { step: 'profile' } });
        return;
      }
      const booking = await requestConsultation(api, body);
      queryClient.setQueryData(queryKeys.booking(booking.id), booking);
      void queryClient.invalidateQueries({ queryKey: queryKeys.bookings });
      void queryClient.invalidateQueries({ queryKey: queryKeys.chat });
      setAsking(false);
      setDraft(null);
      if (router.canDismiss()) router.dismissAll();
      router.push({ pathname: '/book/done', params: { id: booking.id } });
    } catch (e) {
      setAsking(false);
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <PrimaryButton label={label ?? t('next')} onPress={() => setAsking(true)} disabled={!body} />
      <ConfirmDialog
        visible={asking}
        title={t('consultAskTitle')}
        body={t('consultAskBody')}
        confirmLabel={t('consultAskButton')}
        cancelLabel={t('cancel')}
        onConfirm={() => void send()}
        onCancel={() => setAsking(false)}
        busy={busy}
      />
    </>
  );
}

import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';

import { deleteMe, queryKeys, updateMe, useApi } from '@uzipsa/api';
import { formatKoreanPhone } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { ConfirmDialog, Field, Hairline, InfoRow, ListRow, SecondaryButton, Txt, light, useToast } from '@uzipsa/ui';

import { useMe } from '../../src/api';
import { clearPending } from '../../src/pending';
import { dropPushToken } from '../../src/push-token';
import { Loading, Screen, Section } from '../../src/screen';

const NAME_MAX = 40;

/** 계정정보: name, phone, joined date, consents, data export, delete account. No identity verification in V1. */
export default function Account() {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const me = useMe();
  const [name, setName] = useState<string | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [busy, setBusy] = useState(false);

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    try {
      await action();
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  const saveName = () =>
    run(async () => {
      await updateMe(api, { name: (name ?? '').trim() });
      await queryClient.invalidateQueries({ queryKey: queryKeys.me });
      void queryClient.invalidateQueries({ queryKey: queryKeys.coupons }); // the first name brings the welcome pack
      setName(null);
    });
  const remove = () =>
    run(async () => {
      // The push token goes first, while the session can still unlink it: no more pushes for this member here.
      await dropPushToken(api);
      await deleteMe(api);
      setDeleting(false);
      await clearPending();
      await api.session.clear();
      toast(t('deleteAccountDone'));
      router.replace('/');
    });

  if (!me.data) {
    return (
      <Screen title={t('moreAccount')}>
        <Loading error={me.error} onRetry={() => void me.refetch()} />
      </Screen>
    );
  }
  const current = name ?? me.data.name ?? '';
  return (
    <Screen title={t('moreAccount')}>
      <Section title={t('accountName')}>
        <Field value={current} onChangeText={setName} accessibilityLabel={t('accountName')} maxLength={NAME_MAX} />
        {name !== null ? (
          <SecondaryButton label={t('save')} onPress={() => void saveName()} disabled={busy || current.trim() === ''} />
        ) : null}
      </Section>
      <InfoRow label={t('accountPhone')} value={formatKoreanPhone(me.data.phone)} />
      <Txt variant="small" color={light.inkMuted}>
        {t('accountJoined', { date: me.data.created_at.slice(0, 10).replace(/-/g, '.') })}
      </Txt>
      <Hairline />
      <ListRow title={t('pvManage')} onPress={() => router.push('/more/consents')} />
      <ListRow title={t('pvExport')} onPress={() => router.push('/more/export')} />
      <ListRow title={t('deleteAccount')} onPress={() => setDeleting(true)} />
      <ConfirmDialog
        visible={deleting}
        title={t('deleteAccount')}
        body={t('deleteAccountBody')}
        confirmLabel={t('deleteAccount')}
        cancelLabel={t('cancel')}
        busy={busy}
        onConfirm={() => void remove()}
        onCancel={() => setDeleting(false)}
      />
    </Screen>
  );
}

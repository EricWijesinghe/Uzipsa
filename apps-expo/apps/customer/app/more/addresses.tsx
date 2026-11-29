import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';

import { deleteAddress, queryKeys, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ConfirmDialog, EmptyState, Icon, ListRow, PrimaryButton, TextButton, useToast } from '@uzipsa/ui';

import { useAddresses } from '../../src/api';
import { Loading, Screen } from '../../src/screen';

/** 주소 관리: saved addresses; a row edits it, 삭제 removes it after a confirmation. */
export default function Addresses() {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const addresses = useAddresses();
  const [removing, setRemoving] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const remove = async (id: string) => {
    setBusy(true);
    try {
      await deleteAddress(api, id);
      await queryClient.invalidateQueries({ queryKey: queryKeys.addresses });
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
      setRemoving(null);
    }
  };

  return (
    <Screen
      title={t('moreAddresses')}
      footer={<PrimaryButton label={t('addressAdd')} onPress={() => router.push('/more/address-form')} />}
    >
      {addresses.data === undefined ? (
        <Loading error={addresses.error} onRetry={() => void addresses.refetch()} />
      ) : null}
      {addresses.data?.length === 0 ? <EmptyState message={t('addressEmpty')} /> : null}
      {(addresses.data ?? []).map((a) => (
        <ListRow
          key={a.id}
          leading={<Icon id="ui_pin" size={28} />}
          title={[a.label, a.size_pyeong ? t('pyeong', { n: a.size_pyeong }) : null].filter(Boolean).join(' · ')}
          subtitle={`${a.road_address} ${a.detail}`}
          trailing={<TextButton label={t('delete')} onPress={() => setRemoving(a.id)} />}
          onPress={() => router.push({ pathname: '/more/address-form', params: { id: a.id } })}
        />
      ))}
      <ConfirmDialog
        visible={removing !== null}
        title={t('delete')}
        confirmLabel={t('delete')}
        cancelLabel={t('cancel')}
        busy={busy}
        onConfirm={() => removing && void remove(removing)}
        onCancel={() => setRemoving(null)}
      />
    </Screen>
  );
}

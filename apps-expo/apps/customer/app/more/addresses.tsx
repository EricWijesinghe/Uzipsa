import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from '../../src/router';
import { useState } from 'react';

import { deleteAddress, queryKeys, useApi, type Address } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { ConfirmDialog, EmptyState, ListRow, PrimaryButton, TextButton, light, useToast } from '@uzipsa/ui';

import { useAddresses } from '../../src/api';
import { Loading, Screen } from '../../src/screen';

/**
 * 주소 관리 (m05): saved addresses; a row edits it (c08b), 삭제 asks first (m05a). The last address can only be edited,
 * so it has no 삭제.
 */
export default function Addresses() {
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const addresses = useAddresses();
  const [removing, setRemoving] = useState<Address | null>(null);
  const [busy, setBusy] = useState(false);
  const list = addresses.data ?? [];

  const remove = async (id: string) => {
    setBusy(true);
    try {
      await deleteAddress(api, id);
      await queryClient.invalidateQueries({ queryKey: queryKeys.addresses });
      toast(t('addrDeleted'));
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
      {addresses.data?.length === 0 ? <EmptyState art="ui_pin" message={t('addressEmpty')} /> : null}
      {list.map((a) => (
        <ListRow
          key={a.id}
          inset={0}
          title={a.label}
          subtitle={[`${a.road_address} ${a.detail}`.trim(), a.size_pyeong ? t('pyeong', { n: a.size_pyeong }) : null]
            .filter(Boolean)
            .join(' · ')}
          trailing={
            list.length > 1 ? (
              <TextButton label={t('delete')} color={light.inkSoft} onPress={() => setRemoving(a)} />
            ) : undefined
          }
          onPress={() => router.push({ pathname: '/more/address-form', params: { id: a.id } })}
        />
      ))}
      <ConfirmDialog
        visible={removing !== null}
        title={t('addrDeleteTitle')}
        body={
          removing
            ? `${removing.label} · ${removing.road_address} ${removing.detail}`.trim() + `\n${t('addrDeleteKeeps')}`
            : undefined
        }
        confirmLabel={t('delete')}
        cancelLabel={t('close')}
        danger
        busy={busy}
        onConfirm={() => removing && void remove(removing.id)}
        onCancel={() => setRemoving(null)}
      />
    </Screen>
  );
}

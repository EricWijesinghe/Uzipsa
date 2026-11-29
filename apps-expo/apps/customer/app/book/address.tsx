import { useRouter } from 'expo-router';

import { useT } from '@uzipsa/i18n';
import { Icon, ListRow, PrimaryButton, TextButton, Txt, light, useToast } from '@uzipsa/ui';

import { useAddresses, useServices } from '../../src/api';
import { updateDraft, useDraft } from '../../src/draft';
import { fitsService } from '../../src/flow';
import { Loading, Screen } from '../../src/screen';

/** 주소 선택 (c08): saved addresses; a home over the service's size limit is offered a consultation instead. */
export default function AddressPick() {
  const { t, service } = useT();
  const router = useRouter();
  const toast = useToast();
  const draft = useDraft();
  const addresses = useAddresses();
  const sv = useServices().data?.find((s) => s.code === draft?.service);
  const list = addresses.data ?? [];

  return (
    <Screen
      title={t('dfAddressTitle')}
      footer={
        <PrimaryButton label={t('next')} disabled={!draft?.addressId} onPress={() => router.push('/book/schedule')} />
      }
    >
      {addresses.data === undefined ? (
        <Loading error={addresses.error} onRetry={() => void addresses.refetch()} />
      ) : list.length === 0 ? (
        <Txt color={light.inkMuted}>{t('addressEmpty')}</Txt>
      ) : null}
      {list.map((a) => {
        const fits = !sv || fitsService(a, sv);
        return (
          <ListRow
            key={a.id}
            leading={<Icon id="ui_pin" size={28} />}
            title={[a.label, a.size_pyeong ? t('pyeong', { n: a.size_pyeong }) : null].filter(Boolean).join(' · ')}
            subtitle={fits ? `${a.road_address} ${a.detail}` : t('dfConsultNote')}
            selected={draft?.addressId === a.id}
            onPress={() =>
              fits
                ? updateDraft({ addressId: a.id })
                : toast(t('dfStudioToast', { service: service(sv?.code ?? ''), max: sv?.max_pyeong ?? 0 }))
            }
          />
        );
      })}
      <TextButton
        label={`+ ${t('addressAdd')}`}
        onPress={() => router.push({ pathname: '/more/address-form', params: { pick: '1' } })}
      />
    </Screen>
  );
}

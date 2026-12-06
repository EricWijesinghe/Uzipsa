import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useRouter } from '../../src/router';
import { Pressable, StyleSheet, View } from 'react-native';

import { useT } from '@uzipsa/i18n';
import { PrimaryButton, SecondaryButton, TextButton, Txt, light, space, useFill, useToast } from '@uzipsa/ui';

import { useAddresses, useServices } from '../../src/api';
import { updateDraft, useDraft } from '../../src/draft';
import { fitsService } from '../../src/flow';
import { Loading, Screen } from '../../src/screen';

const RADIO = 22;

/**
 * 주소 선택 (c08): saved addresses as thin-lined rows with 수정 and a radio, then 주소 추가; a home over the service's
 * size limit is offered a consultation instead.
 */
export default function AddressPick() {
  const { t, service } = useT();
  const router = useRouter();
  const toast = useToast();
  const { fill } = useFill();
  const draft = useDraft();
  const addresses = useAddresses();
  const sv = useServices().data?.find((s) => s.code === draft?.service);
  const list = addresses.data ?? [];

  return (
    <Screen
      footer={
        <PrimaryButton label={t('next')} disabled={!draft?.addressId} onPress={() => router.push('/book/schedule')} />
      }
    >
      <Txt variant="headline" accessibilityRole="header">
        {t('dfAddressTitle')}
      </Txt>
      {addresses.data === undefined ? (
        <Loading error={addresses.error} onRetry={() => void addresses.refetch()} />
      ) : list.length === 0 ? (
        <Txt color={light.inkMuted}>{t('addressEmpty')}</Txt>
      ) : null}
      <View>
        {list.map((a) => {
          const fits = !sv || fitsService(a, sv);
          const selected = draft?.addressId === a.id;
          const line = [
            `${a.road_address} ${a.detail}`.trim(),
            a.size_pyeong ? t('pyeong', { n: a.size_pyeong }) : null,
          ]
            .filter(Boolean)
            .join(' · ');
          return (
            <View key={a.id} style={s.row}>
              <View style={s.grow}>
                <Pressable
                  accessibilityRole="radio"
                  accessibilityState={{ checked: selected }}
                  accessibilityLabel={[a.label, line].filter(Boolean).join(', ')}
                  onPress={() =>
                    fits
                      ? updateDraft({ addressId: a.id })
                      : toast(t('dfStudioToast', { service: service(sv?.code ?? ''), max: sv?.max_pyeong ?? 0 }))
                  }
                >
                  {a.label ? <Txt weight="700">{a.label}</Txt> : null}
                  <Txt variant="small" color={light.inkSoft}>
                    {fits ? line : t('dfConsultNote')}
                  </Txt>
                </Pressable>
                <View style={s.edit}>
                  <TextButton
                    label={t('edit')}
                    onPress={() => router.push({ pathname: '/more/address-form', params: { id: a.id } })}
                  />
                </View>
              </View>
              <View style={[s.radio, selected ? { borderWidth: 7, borderColor: fill } : null]} />
            </View>
          );
        })}
      </View>
      <View style={s.add}>
        <SecondaryButton
          label={t('addressAdd')}
          icon={<MaterialIcons name="add" size={18} color={light.ink} />}
          onPress={() => router.push({ pathname: '/more/address-form', params: { pick: '1' } })}
        />
      </View>
    </Screen>
  );
}

const s = StyleSheet.create({
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingVertical: 14,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  grow: { flex: 1 },
  edit: { alignItems: 'flex-start', marginLeft: -space.sm },
  radio: { width: RADIO, height: RADIO, borderRadius: RADIO / 2, borderWidth: 1.5, borderColor: light.inkFaint },
  add: { alignItems: 'center', paddingTop: space.xs },
});

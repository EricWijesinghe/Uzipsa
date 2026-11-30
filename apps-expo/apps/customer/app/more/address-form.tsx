import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';

import { createAddress, getFeatures, queryKeys, searchAddress, updateAddress, useApi, type Json } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, FilterChips, ListRow, PrimaryButton, SecondaryButton, Txt, light, useToast } from '@uzipsa/ui';

import { useAddresses } from '../../src/api';
import { updateDraft } from '../../src/draft';
import { isDistrict, parsePyeong, SEOUL_DISTRICTS } from '../../src/districts';
import { Screen, Section } from '../../src/screen';

const MIN_QUERY = 2;
const str = (v: unknown) => (typeof v === 'string' ? v : '');

/**
 * Address form: road-address search (or typed input when the server has no search key), detail, district and size.
 * Opened from the address step (`pick=1`) it also picks the saved address for the request.
 */
export default function AddressForm() {
  const { id, pick } = useLocalSearchParams<{ id?: string; pick?: string }>();
  const { t, lang, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const existing = useAddresses().data?.find((a) => a.id === id);
  const features = useQuery({ queryKey: ['features'], queryFn: () => getFeatures(api) });
  const [kind, setKind] = useState<'home' | 'office'>(existing?.kind === 'office' ? 'office' : 'home');
  const [label, setLabel] = useState(existing?.label ?? '');
  const [road, setRoad] = useState(existing?.road_address ?? '');
  const [detail, setDetail] = useState(existing?.detail ?? '');
  const [district, setDistrict] = useState(existing?.district_code ?? '');
  const [size, setSize] = useState(existing?.size_pyeong ? String(existing.size_pyeong) : '');
  const [q, setQ] = useState('');
  const [results, setResults] = useState<Json[] | null>(null);
  const [searchOff, setSearchOff] = useState(false);
  const [busy, setBusy] = useState(false);
  const canSearch = features.data?.address_search === true && !searchOff;
  const pyeong = parsePyeong(size);
  const valid = road.trim() !== '' && detail.trim() !== '' && isDistrict(district) && pyeong !== null;

  const search = async () => {
    if (q.trim().length < MIN_QUERY) return toast(t('addressSearchMinChars'));
    setBusy(true);
    try {
      setResults((await searchAddress(api, q.trim())).results);
    } catch {
      setSearchOff(true); // no key or the service is down: typed input instead
    } finally {
      setBusy(false);
    }
  };

  const save = async () => {
    if (!valid || pyeong === null) return toast(t('addressRequired'));
    setBusy(true);
    try {
      const body = {
        kind,
        label: label.trim() || t(kind === 'home' ? 'addressHome' : 'addressOffice'),
        road_address: road.trim(),
        detail: detail.trim(),
        district_code: district,
        size_pyeong: pyeong,
      };
      const saved = existing ? await updateAddress(api, existing.id, body) : await createAddress(api, body);
      await queryClient.invalidateQueries({ queryKey: queryKeys.addresses });
      if (pick) updateDraft({ addressId: saved.id });
      toast(t('addressSaved'));
      router.back();
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Screen
      title={t('addressTitle')}
      footer={<PrimaryButton label={t('save')} busy={busy} disabled={!valid} onPress={() => void save()} />}
    >
      <FilterChips
        options={[
          { key: 'home', label: t('addressHome') },
          { key: 'office', label: t('addressOffice') },
        ]}
        value={kind}
        onChange={setKind}
      />
      <Field
        value={label}
        onChangeText={setLabel}
        placeholder={t('addressLabelHint')}
        accessibilityLabel={t('addressLabel')}
        maxLength={20}
      />
      {canSearch ? (
        <Section title={t('addressRoad')}>
          <Field
            value={q}
            onChangeText={setQ}
            placeholder={t('addressSearchHint')}
            accessibilityLabel={t('addressSearchHint')}
            onSubmitEditing={() => void search()}
            returnKeyType="search"
          />
          <SecondaryButton label={t('addressSearchButton')} onPress={() => void search()} disabled={busy} />
          {results?.length === 0 ? <Txt color={light.inkMuted}>{t('addressNoResults')}</Txt> : null}
          {(results ?? []).map((r, i) => (
            <ListRow
              key={`${str(r.road_address)}-${i}`}
              title={str(r.road_address)}
              subtitle={str(r.jibun_address)}
              selected={road === str(r.road_address)}
              onPress={() => {
                setRoad(str(r.road_address));
                if (isDistrict(str(r.district_code))) setDistrict(str(r.district_code));
                setResults(null); // collapse the list so the pick is obvious (shown in bold below)
              }}
            />
          ))}
        </Section>
      ) : (
        <Section title={t('addressRoad')}>
          {searchOff ? (
            <Txt variant="small" color={light.inkMuted}>
              {t('addressSearchFailedHint')}
            </Txt>
          ) : features.data ? (
            <Txt variant="small" color={light.inkMuted}>
              {t('addressSearchOffHint')}
            </Txt>
          ) : null}
          <Field
            value={road}
            onChangeText={setRoad}
            accessibilityLabel={t('addressRoad')}
            placeholder={t('addressRoad')}
          />
        </Section>
      )}
      {canSearch && road ? <Txt weight="700">{road}</Txt> : null}
      <Field
        value={detail}
        onChangeText={setDetail}
        placeholder={t('addressDetail')}
        accessibilityLabel={t('addressDetail')}
      />
      <Section title={t('addressDistrict')}>
        <FilterChips
          options={SEOUL_DISTRICTS.map((d) => ({ key: d.code, label: lang === 'ko' ? d.ko : d.en }))}
          value={district}
          onChange={setDistrict}
        />
      </Section>
      <Section title={t('addressSize')}>
        <Field
          value={size}
          onChangeText={(v) => setSize(v.replace(/\D/g, '').slice(0, 3))}
          keyboardType="number-pad"
          accessibilityLabel={t('addressSize')}
        />
        <Txt variant="small" color={light.inkMuted}>
          {t('addressSizeHelp')}
        </Txt>
      </Section>
    </Screen>
  );
}

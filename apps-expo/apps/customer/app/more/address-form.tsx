import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useState, type ReactNode } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { createAddress, getFeatures, queryKeys, searchAddress, updateAddress, useApi, type Json } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import {
  Field,
  FilterChips,
  ListRow,
  PrimaryButton,
  SecondaryButton,
  Txt,
  light,
  radii,
  space,
  useFill,
  useToast,
} from '@uzipsa/ui';

import { useAddresses } from '../../src/api';
import { updateDraft } from '../../src/draft';
import { districtOf, isDistrict, parsePyeong } from '../../src/districts';
import { Screen } from '../../src/screen';

const MIN_QUERY = 2;
const GLYPH = 22;
const str = (v: unknown) => (typeof v === 'string' ? v : '');

/** 이 주소를 뭐라고 부를까요? The name is saved as the label; 회사 is an office, the rest homes. */
const NAMES: readonly { key: string; label: MessageKey; kind: 'home' | 'office' }[] = [
  { key: 'home', label: 'addrNameHome', kind: 'home' },
  { key: 'office', label: 'addrNameOffice', kind: 'office' },
  { key: 'parents', label: 'addrNameParents', kind: 'home' },
  { key: 'other', label: 'addrNameOther', kind: 'home' },
];

/**
 * 주소 추가 (c08a) / 주소 수정 (c08b, `id`): 주소 opens the road-address search (typed input when the server has no
 * search key), then 상세 주소, 평수 and a name. The district (any 시·군·구 in the country) comes from the search, or from a
 * typed Seoul road's words. An address outside the console's service regions is still saved, with a note: the customer
 * can still ask for a consultation. Opened from the address step (`pick=1`) it also picks the address.
 */
export default function AddressForm() {
  const { id, pick } = useLocalSearchParams<{ id?: string; pick?: string }>();
  const { t, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const { fill } = useFill();
  const existing = useAddresses().data?.find((a) => a.id === id);
  const features = useQuery({ queryKey: ['features'], queryFn: () => getFeatures(api) });
  const [kind, setKind] = useState<'home' | 'office'>(existing?.kind === 'office' ? 'office' : 'home');
  const [label, setLabel] = useState(existing?.label ?? '');
  const [road, setRoad] = useState(existing?.road_address ?? '');
  const [detail, setDetail] = useState(existing?.detail ?? '');
  const [district, setDistrict] = useState(existing?.district_code ?? '');
  const [outside, setOutside] = useState(false);
  const [size, setSize] = useState(existing?.size_pyeong ? String(existing.size_pyeong) : '');
  const [searching, setSearching] = useState(false);
  const [q, setQ] = useState('');
  const [results, setResults] = useState<Json[] | null>(null);
  const [searchOff, setSearchOff] = useState(false);
  const [busy, setBusy] = useState(false);
  const canSearch = features.data?.address_search === true && !searchOff;
  const pyeong = parsePyeong(size);
  const valid = road.trim() !== '' && detail.trim() !== '' && isDistrict(district) && pyeong !== null;
  const name = NAMES.find((n) => t(n.label) === label)?.key ?? '';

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

  const typeRoad = (v: string) => {
    setRoad(v);
    setOutside(false);
    const d = districtOf(v);
    if (d) setDistrict(d);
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
      toast(t(existing ? 'addressSaved' : 'addrAdded'));
      router.back();
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Screen
      title={t(id ? 'addrEditTitle' : 'addressAdd')}
      footer={<PrimaryButton label={t('save')} busy={busy} disabled={!valid} onPress={() => void save()} />}
    >
      <View style={s.form}>
        <Labeled label={t('addrRoad')}>
          {canSearch ? (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={t('addrRoad')}
              onPress={() => setSearching((v) => !v)}
              style={[s.box, searching ? { borderColor: fill } : null]}
            >
              <MaterialIcons name="search" size={GLYPH} color={light.inkMuted} />
              <Txt color={road ? light.ink : light.inkMuted} style={s.grow}>
                {road || t('addressSearchHint')}
              </Txt>
            </Pressable>
          ) : (
            <>
              {searchOff || features.data ? (
                <Txt variant="small" color={light.inkMuted}>
                  {t(searchOff ? 'addressSearchFailedHint' : 'addressSearchOffHint')}
                </Txt>
              ) : null}
              <Field value={road} onChangeText={typeRoad} accessibilityLabel={t('addrRoad')} />
            </>
          )}
        </Labeled>
        {canSearch && searching ? (
          <View style={s.search}>
            <Field
              value={q}
              onChangeText={setQ}
              placeholder={t('addressSearchHint')}
              accessibilityLabel={t('addressSearchHint')}
              onSubmitEditing={() => void search()}
              returnKeyType="search"
              autoFocus
            />
            <SecondaryButton label={t('addressSearchButton')} onPress={() => void search()} disabled={busy} />
            {results?.length === 0 ? <Txt color={light.inkMuted}>{t('addressNoResults')}</Txt> : null}
            {(results ?? []).map((r, i) => (
              <ListRow
                key={`${str(r.road_address)}-${i}`}
                title={str(r.road_address)}
                subtitle={str(r.jibun_address)}
                inset={0}
                onPress={() => {
                  setRoad(str(r.road_address));
                  setDistrict(isDistrict(str(r.district_code)) ? str(r.district_code) : '');
                  setOutside(r.in_service_area === false);
                  setResults(null);
                  setSearching(false);
                }}
              />
            ))}
          </View>
        ) : null}
        {road.trim() && !isDistrict(district) ? (
          <Txt variant="small" color={light.inkMuted}>
            {t('addressAreaUnknown')}
          </Txt>
        ) : null}
        {outside ? (
          <Txt variant="small" color={light.inkMuted}>
            {t('addressOutsideArea')}
          </Txt>
        ) : null}
        <Labeled label={t('addrDetail')}>
          <Field value={detail} onChangeText={setDetail} accessibilityLabel={t('addrDetail')} />
        </Labeled>
        <Labeled label={t('addrSize')} hint={existing ? undefined : t('addrSizeHelp')}>
          <View>
            <Field
              value={size}
              onChangeText={(v) => setSize(v.replace(/\D/g, '').slice(0, 3))}
              keyboardType="number-pad"
              accessibilityLabel={t('addrSize')}
              style={s.sizeField}
            />
            <Txt color={light.inkMuted} style={s.unit} accessible={false}>
              {t('addrSizeUnit')}
            </Txt>
          </View>
        </Labeled>
        <View style={s.names}>
          <Txt variant="small" color={light.inkMuted}>
            {t('addrNameTitle')}
          </Txt>
          <FilterChips
            options={NAMES.map((n) => ({ key: n.key, label: t(n.label) }))}
            value={name}
            onChange={(key) => {
              const n = NAMES.find((x) => x.key === key);
              if (!n) return;
              setLabel(t(n.label));
              setKind(n.kind);
            }}
            inset={0}
            wrap
          />
        </View>
        {existing ? (
          <Txt variant="small" color={light.inkMuted}>
            {t('addrEditNote')}
          </Txt>
        ) : null}
      </View>
    </Screen>
  );
}

/** Grey label over its input, an optional help line under it. */
function Labeled({ label, hint, children }: { label: string; hint?: string; children: ReactNode }) {
  return (
    <View style={s.labeled}>
      <Txt variant="small" color={light.inkMuted}>
        {label}
      </Txt>
      {children}
      {hint ? (
        <Txt variant="small" color={light.inkMuted}>
          {hint}
        </Txt>
      ) : null}
    </View>
  );
}

const s = StyleSheet.create({
  form: { gap: space.xl },
  labeled: { gap: space.xs },
  names: { gap: space.sm },
  search: { gap: space.sm },
  grow: { flex: 1 },
  // The search opener drawn like an input (Field), so the form reads as one column of fields.
  box: {
    minHeight: 56,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    paddingHorizontal: space.lg,
    borderRadius: radii.input,
    borderWidth: 1.5,
    borderColor: 'transparent',
    backgroundColor: light.surfaceHigh,
  },
  sizeField: { paddingRight: space.huge },
  unit: { position: 'absolute', right: space.lg, top: 0, bottom: 0, textAlignVertical: 'center', lineHeight: 56 },
});

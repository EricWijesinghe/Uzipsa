// 서비스 가격 › 서비스 지역 (M26.3): the office's service areas in order, each with its Korean and English name and an
// on/off switch; below, 시·도 chips open that province's 시·군·구 (the server's nationwide list) to add one by one or all
// at once. One 저장 sends the whole list; an area is never deleted, only switched off. The search pages, the sitemap
// and the customer's "아직 서비스 지역이 아니에요" note follow the saved list.

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import {
  saveServiceAreas,
  serviceAreas,
  useApi,
  useSession,
  type AreaDistrict,
  type AreaProvince,
  type ServiceArea,
  type ServiceAreaInput,
  type ServiceAreas,
} from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Field, FilterChips, MIN_TOUCH, PrimaryButton, SecondaryButton, Txt, light, space } from '@uzipsa/ui';

import { Loaded, Muted, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';
import { CellSwitch, Table, Td, Tr } from './table';

/** One row as edited: `code` once saved, `district` while it is new; `prefixes` say which districts it covers. */
export interface AreaRow {
  code: string | null;
  district: string | null;
  name: string;
  nameEn: string;
  active: boolean;
  prefixes: string[];
}

export const areaRows = (items: ServiceArea[]): AreaRow[] =>
  items.map((a) => ({
    code: a.code,
    district: null,
    name: a.name,
    nameEn: a.name_en ?? '',
    active: a.active,
    prefixes: a.districts,
  }));

/** The rows with `districts` added at the end, each one not on the list yet (a saved row covering it counts). */
export function addDistricts(rows: AreaRow[], districts: AreaDistrict[]): AreaRow[] {
  const added = districts
    .filter((d) => !rows.some((r) => r.district === d.code || r.prefixes.includes(d.code)))
    .map((d) => ({
      code: null,
      district: d.code,
      name: d.label,
      nameEn: d.label_en,
      active: true,
      prefixes: [d.code],
    }));
  return [...rows, ...added];
}

/** The row at `i` moved `by` places (-1 up, 1 down); the rows unchanged at either end. */
export function moved(rows: AreaRow[], i: number, by: number): AreaRow[] {
  const j = i + by;
  const a = rows[i];
  const b = rows[j];
  if (!a || !b) return rows;
  const out = [...rows];
  out[i] = b;
  out[j] = a;
  return out;
}

export const areasBody = (rows: AreaRow[]): ServiceAreaInput[] =>
  rows.map((r) => ({
    code: r.code,
    district: r.code ? null : r.district,
    name: r.name.trim(),
    name_en: r.nameEn.trim() || null,
    active: r.active,
  }));

/** The quick buttons: DODA's home provinces (전라남도, 광주광역시). */
const QUICK = ['46', '29'];

export function AreasTab() {
  const areas = useAdmin(['service-areas'], serviceAreas);
  return <Loaded query={areas}>{(data) => <AreasForm key={JSON.stringify(data.items)} data={data} />}</Loaded>;
}

function AreasForm({ data }: { data: ServiceAreas }) {
  const { t, lang } = useT();
  const api = useApi();
  const { role } = useSession();
  const { run, busy } = useRun();
  const admin = isAdmin(role);
  const [rows, setRows] = useState(() => areaRows(data.items));
  const [province, setProvince] = useState(QUICK[0] ?? '');
  const [dirty, setDirty] = useState(false);
  const change = (next: AreaRow[]) => {
    setRows(next);
    setDirty(true);
  };
  const patch = (i: number, p: Partial<AreaRow>) => change(rows.map((r, k) => (k === i ? { ...r, ...p } : r)));
  const nameOf = (p: AreaProvince) => (lang === 'en' ? p.name_en : p.name);
  const picked = data.provinces.find((p) => p.code === province);
  const left = picked ? addDistricts(rows, picked.districts).slice(rows.length) : [];
  return (
    <View style={s.wrap}>
      <Muted>{t('saHint')}</Muted>
      {rows.length === 0 ? <Muted>{t('saEmpty')}</Muted> : null}
      {rows.length > 0 ? (
        <Table>
          <Tr head>
            <Td head flex={2}>
              {t('saColName')}
            </Td>
            <Td head flex={2}>
              {t('saColNameEn')}
            </Td>
            <Td head width={140}>
              {t('saColOrder')}
            </Td>
            <Td head width={48} end>
              {t('saColOn')}
            </Td>
          </Tr>
          {rows.map((r, i) => (
            <Tr key={r.code ?? `new-${r.district}`} faded={!r.active}>
              <Td flex={2}>
                <Field
                  accessibilityLabel={t('saColName')}
                  value={r.name}
                  onChangeText={(v) => patch(i, { name: v })}
                  editable={admin}
                />
              </Td>
              <Td flex={2}>
                <Field
                  accessibilityLabel={t('saColNameEn')}
                  value={r.nameEn}
                  onChangeText={(v) => patch(i, { nameEn: v })}
                  editable={admin}
                />
              </Td>
              <Td width={140}>
                {admin ? (
                  <View style={s.order}>
                    <Step
                      icon="arrow-upward"
                      label={t('saUp', { name: r.name })}
                      onPress={() => change(moved(rows, i, -1))}
                    />
                    <Step
                      icon="arrow-downward"
                      label={t('saDown', { name: r.name })}
                      onPress={() => change(moved(rows, i, 1))}
                    />
                    {r.code ? null : (
                      <Step
                        icon="close"
                        label={t('saRemove', { name: r.name })}
                        onPress={() => change(rows.filter((_, k) => k !== i))}
                      />
                    )}
                  </View>
                ) : null}
              </Td>
              <Td width={48} end>
                <CellSwitch
                  label={`${r.name} ${t('saColOn')}`}
                  value={r.active}
                  onChange={(on) => (admin ? patch(i, { active: on }) : undefined)}
                />
              </Td>
            </Tr>
          ))}
        </Table>
      ) : null}
      {admin ? (
        <View style={s.actions}>
          <PrimaryButton
            compact
            label={t('save')}
            busy={busy}
            onPress={() => void run(() => saveServiceAreas(api, areasBody(rows)), { done: 'cSaved' })}
          />
          {dirty ? <Muted>{t('saUnsaved')}</Muted> : null}
        </View>
      ) : null}
      {admin ? (
        <View style={s.add}>
          <Txt variant="label" weight="700" accessibilityRole="header">
            {t('saAddTitle')}
          </Txt>
          <Muted>{t('saPickProvince')}</Muted>
          <View style={s.actions}>
            {QUICK.map((code) => {
              const p = data.provinces.find((x) => x.code === code);
              return p ? (
                <SecondaryButton
                  key={code}
                  label={t('saAddAll', { province: nameOf(p) })}
                  onPress={() => change(addDistricts(rows, p.districts))}
                />
              ) : null;
            })}
          </View>
          <FilterChips
            wrap
            inset={0}
            options={data.provinces.map((p) => ({ key: p.code, label: nameOf(p) }))}
            value={province}
            onChange={setProvince}
          />
          {picked && left.length === 0 ? <Muted>{t('saAllAdded')}</Muted> : null}
          {picked && left.length > 0 ? (
            <>
              <FilterChips
                wrap
                inset={0}
                options={left.map((r) => ({ key: r.district ?? '', label: r.name }))}
                value=""
                onChange={(code) =>
                  change(
                    addDistricts(
                      rows,
                      picked.districts.filter((d) => d.code === code),
                    ),
                  )
                }
              />
              {QUICK.includes(picked.code) ? null : (
                <View style={s.actions}>
                  <SecondaryButton
                    label={t('saAddAll', { province: nameOf(picked) })}
                    onPress={() => change(addDistricts(rows, picked.districts))}
                  />
                </View>
              )}
            </>
          ) : null}
        </View>
      ) : null}
    </View>
  );
}

function Step({
  icon,
  label,
  onPress,
}: {
  icon: 'arrow-upward' | 'arrow-downward' | 'close';
  label: string;
  onPress: () => void;
}) {
  return (
    <Pressable accessibilityRole="button" accessibilityLabel={label} onPress={onPress} style={s.step}>
      <MaterialIcons name={icon} size={18} color={light.inkSoft} />
    </Pressable>
  );
}

const s = StyleSheet.create({
  wrap: { gap: space.md },
  order: { flexDirection: 'row' },
  step: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  actions: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: space.sm },
  add: { gap: space.sm, marginTop: space.lg },
});

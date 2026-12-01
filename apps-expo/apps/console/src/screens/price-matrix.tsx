// 견적 단가 (M2.6, feature.leads): the phone-quote price table. Every staff member quotes from it; admins add rows
// (region x brand x source x service, price per pyeong, size bands), switch rows off, and set the shared condition and
// housing multipliers and the add-ons. The server rounds the band price to whole won before the size (counselor desk).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  createPriceRow,
  priceMatrix,
  priceQuote,
  putPriceExtras,
  updatePriceRow,
  useApi,
  useSession,
  type Json,
} from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, SecondaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Reveal, Screen, str, toInt, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';

const CONDITIONS: Record<string, MessageKey> = { new: 'pmCondNew', old: 'pmCondOld', occupied: 'pmCondOccupied' };
const HOUSING: Record<string, MessageKey> = {
  apartment: 'pmHouseApartment',
  villa: 'pmHouseVilla',
  detached: 'pmHouseDetached',
  commercial: 'pmHouseCommercial',
};

export interface TierInput {
  max_pyeong: number | null;
  multiplier: number;
}

/** "10:2, 30:0.933333, *:1" -> bands (up to 6 decimals); '' -> none; null when a part is malformed or two bands share an upper bound. */
export function parseTiers(text: string): TierInput[] | null {
  const parts = text
    .split(',')
    .map((p) => p.trim())
    .filter(Boolean);
  const out: TierInput[] = [];
  for (const part of parts) {
    const m = /^(\*|\d{1,4})\s*:\s*(\d{1,2}(?:\.\d{1,6})?)$/.exec(part);
    if (!m) return null;
    const max = m[1] === '*' ? null : Number(m[1]);
    const multiplier = Number(m[2]);
    if (max === 0 || multiplier <= 0 || out.some((o) => o.max_pyeong === max)) return null;
    out.push({ max_pyeong: max, multiplier });
  }
  return out;
}

type Pick = { key: string; label: string };
const picks = (rows: unknown, any: string, keyOf: (r: Json) => string): Pick[] => [
  { key: '', label: any },
  ...((rows as Json[] | undefined) ?? []).map((r) => ({ key: keyOf(r), label: str(r.name) })),
];

export default function PriceMatrixScreen() {
  const { t } = useT();
  const { role } = useSession();
  const features = useAdmin(['features'], adminFeatures).data;
  const on = features?.features?.leads === true;
  const matrix = useAdmin(['price-matrix'], priceMatrix, on);
  if (features && !on) {
    return (
      <Screen>
        <Muted>{t('ldOff')}</Muted>
      </Screen>
    );
  }
  return (
    <Screen>
      <Loaded query={matrix}>
        {(m) => (
          <>
            <QuoteCard m={m} />
            <RowsCard m={m} admin={isAdmin(role)} />
            {isAdmin(role) ? <ExtrasCard m={m} /> : <Muted>{t('pmReadOnly')}</Muted>}
          </>
        )}
      </Loaded>
    </Screen>
  );
}

function QuoteCard({ m }: { m: Json }) {
  const { t, won } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [region, setRegion] = useState('');
  const [brand, setBrand] = useState('');
  const [source, setSource] = useState('');
  const [pyeong, setPyeong] = useState('');
  const [condition, setCondition] = useState('new');
  const [housing, setHousing] = useState('apartment');
  const [quote, setQuote] = useState<Json | null | undefined>(undefined);
  // The last quote found, so the breakdown fades out with its numbers when a new ask finds no row.
  const [shown, setShown] = useState<Json | null>(null);
  const size = toInt(pyeong);
  const calc = async () => {
    const r = await run(() =>
      priceQuote(api, {
        pyeong: size,
        region_code: region || undefined,
        brand_id: brand || undefined,
        source_id: source || undefined,
        condition,
        housing,
      }),
    );
    if (!r) return;
    setQuote(r.quote);
    if (r.quote) setShown(r.quote);
  };
  const n = (k: string) => Number(shown?.[k] ?? 0);
  return (
    <Card title={t('pmQuoteTitle')}>
      <FilterChips
        inset={0}
        options={picks(m.regions, t('pmAny'), (r) => str(r.code))}
        value={region}
        onChange={setRegion}
      />
      <FilterChips
        inset={0}
        options={picks(m.brands, t('pmBrand'), (r) => str(r.id))}
        value={brand}
        onChange={setBrand}
      />
      <FilterChips
        inset={0}
        options={picks(m.sources, t('pmSource'), (r) => str(r.id))}
        value={source}
        onChange={setSource}
      />
      <LabeledField label={t('pmPyeong')} value={pyeong} onChangeText={setPyeong} keyboardType="number-pad" />
      <FilterChips
        inset={0}
        options={Object.entries(CONDITIONS).map(([key, k]) => ({ key, label: t(k) }))}
        value={condition}
        onChange={setCondition}
      />
      <FilterChips
        inset={0}
        options={Object.entries(HOUSING).map(([key, k]) => ({ key, label: t(k) }))}
        value={housing}
        onChange={setHousing}
      />
      <PrimaryButton compact label={t('pmCalc')} onPress={() => void calc()} disabled={!size} busy={busy} />
      <Reveal show={quote === null}>
        <Muted>{t('pmNoRow')}</Muted>
      </Reveal>
      <Reveal show={!!quote}>
        <View style={s.result}>
          <Txt weight="700">{t('pmTotal', { total: won(n('total')), low: won(n('low')), high: won(n('high')) })}</Txt>
          <Muted>
            {t('pmQuoteLine', {
              per: won(n('tier_price_per_pyeong')),
              pyeong: n('pyeong'),
              area: won(n('area_amount')),
            })}
          </Muted>
        </View>
      </Reveal>
    </Card>
  );
}

function RowsCard({ m, admin }: { m: Json; admin: boolean }) {
  const { t, won } = useT();
  const rows = (m.items as Json[] | undefined) ?? [];
  const name = (list: unknown, id: unknown, key = 'id') =>
    str(((list as Json[] | undefined) ?? []).find((r) => str(r[key]) === str(id))?.name);
  return (
    <Card title={t('pmRowsTitle')}>
      {rows.length === 0 ? <Muted>{t('pmRowsEmpty')}</Muted> : null}
      {rows.map((r) => (
        <PriceRow
          key={str(r.id)}
          row={r}
          admin={admin}
          title={[
            name(m.regions, r.region_code, 'code') || t('pmAny'),
            name(m.brands, r.brand_id),
            name(m.sources, r.inflow_source_id),
            str(r.service),
          ]
            .filter(Boolean)
            .join(' · ')}
          bands={((r.tiers as Json[] | undefined) ?? [])
            .map((x) => `${x.max_pyeong ?? '*'}:${str(x.multiplier)}`)
            .join(', ')}
          price={won(Number(r.price_per_pyeong))}
        />
      ))}
      {admin ? <NewRow m={m} /> : null}
    </Card>
  );
}

function PriceRow({
  row,
  admin,
  title,
  bands,
  price,
}: {
  row: Json;
  admin: boolean;
  title: string;
  bands: string;
  price: string;
}) {
  const { t } = useT();
  const api = useApi();
  const { run } = useRun();
  const [perPyeong, setPerPyeong] = useState(str(row.price_per_pyeong));
  const active = row.active !== false;
  const body = (patch: Json): Json => ({
    brand_id: row.brand_id ?? null,
    region_code: row.region_code ?? null,
    inflow_source_id: row.inflow_source_id ?? null,
    service: row.service,
    price_per_pyeong: Number(row.price_per_pyeong),
    active,
    tiers: ((row.tiers as Json[] | undefined) ?? []).map((x) => ({
      max_pyeong: x.max_pyeong ?? null,
      multiplier: Number(x.multiplier),
    })),
    ...patch,
  });
  const save = (patch: Json) => void run(() => updatePriceRow(api, Number(row.id), body(patch)), { done: 'cSaved' });
  return (
    <View style={s.row}>
      <Txt weight="700">{active ? title : `${title} · ${t('pmOff')}`}</Txt>
      <Muted>{[price, bands].filter(Boolean).join(' · ')}</Muted>
      {admin ? (
        <View style={s.buttons}>
          <LabeledField
            label={t('pmPerPyeong')}
            value={perPyeong}
            onChangeText={setPerPyeong}
            keyboardType="number-pad"
          />
          <SecondaryButton
            label={t('pmSavePrice')}
            onPress={() => save({ price_per_pyeong: toInt(perPyeong) })}
            disabled={!toInt(perPyeong)}
          />
          <TextButton label={t(active ? 'pmSwitchOff' : 'pmSwitchOn')} onPress={() => save({ active: !active })} />
        </View>
      ) : null}
    </View>
  );
}

function NewRow({ m }: { m: Json }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [region, setRegion] = useState('');
  const [brand, setBrand] = useState('');
  const [source, setSource] = useState('');
  const [service, setService] = useState('move_in');
  const [perPyeong, setPerPyeong] = useState('');
  const [bands, setBands] = useState('');
  const add = async () => {
    const tiers = parseTiers(bands);
    if (!tiers) return toast(t('pmTiersInvalid'));
    const ok = await run(
      () =>
        createPriceRow(api, {
          region_code: region || null,
          brand_id: brand ? Number(brand) : null,
          inflow_source_id: source ? Number(source) : null,
          service: service.trim(),
          price_per_pyeong: toInt(perPyeong),
          tiers,
        }),
      { done: 'cSaved' },
    );
    if (ok) setPerPyeong('');
  };
  return (
    <View style={s.add}>
      <Txt weight="700">{t('pmAdd')}</Txt>
      <FilterChips
        inset={0}
        options={picks(m.regions, t('pmRegion'), (r) => str(r.code))}
        value={region}
        onChange={setRegion}
      />
      <FilterChips
        inset={0}
        options={picks(m.brands, t('pmBrand'), (r) => str(r.id))}
        value={brand}
        onChange={setBrand}
      />
      <FilterChips
        inset={0}
        options={picks(m.sources, t('pmSource'), (r) => str(r.id))}
        value={source}
        onChange={setSource}
      />
      <LabeledField label={t('pmService')} value={service} onChangeText={setService} autoCapitalize="none" />
      <LabeledField label={t('pmPerPyeong')} value={perPyeong} onChangeText={setPerPyeong} keyboardType="number-pad" />
      <LabeledField
        label={t('pmTiers')}
        hint={t('pmTiersHint')}
        value={bands}
        onChangeText={setBands}
        autoCapitalize="none"
      />
      <PrimaryButton
        compact
        label={t('pmAdd')}
        onPress={() => void add()}
        disabled={!toInt(perPyeong) || !service.trim()}
        busy={busy}
      />
    </View>
  );
}

function ExtrasCard({ m }: { m: Json }) {
  const { t, won } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const adjustments = (m.adjustments as Json[] | undefined) ?? [];
  const [values, setValues] = useState<Record<string, string>>(() =>
    Object.fromEntries(adjustments.map((a) => [`${str(a.kind)}:${str(a.code)}`, str(a.multiplier)])),
  );
  const [addon, setAddon] = useState({ code: '', name: '', price: '' });
  const label = (a: Json) => t((a.kind === 'condition' ? CONDITIONS : HOUSING)[str(a.code)] ?? 'pmAny');
  const saveAdjustments = () =>
    void run(
      () =>
        putPriceExtras(api, {
          adjustments: Object.entries(values).map(([k, v]) => {
            const [kind, code] = k.split(':');
            return { kind, code, multiplier: Number(v) };
          }),
        }),
      { done: 'cSaved' },
    );
  const saveAddon = async () => {
    const ok = await run(
      () =>
        putPriceExtras(api, {
          addons: [{ code: addon.code.trim(), name: addon.name.trim(), price: toInt(addon.price) ?? 0 }],
        }),
      { done: 'cSaved' },
    );
    if (ok) setAddon({ code: '', name: '', price: '' });
  };
  return (
    <>
      <Card title={t('pmExtrasTitle')}>
        {adjustments.map((a) => {
          const k = `${str(a.kind)}:${str(a.code)}`;
          return (
            <LabeledField
              key={k}
              label={label(a)}
              value={values[k] ?? ''}
              onChangeText={(v) => setValues({ ...values, [k]: v })}
              keyboardType="decimal-pad"
            />
          );
        })}
        <SecondaryButton label={t('pmExtrasSave')} onPress={saveAdjustments} disabled={busy} />
      </Card>
      <Card title={t('pmAddonsTitle')}>
        {((m.addons as Json[] | undefined) ?? []).map((a) => (
          <Txt
            key={str(a.code)}
          >{`${str(a.name)} · ${won(Number(a.price))}${a.active === false ? ` · ${t('pmOff')}` : ''}`}</Txt>
        ))}
        <LabeledField
          label={t('pmAddonCode')}
          value={addon.code}
          onChangeText={(code) => setAddon({ ...addon, code })}
          autoCapitalize="none"
        />
        <LabeledField
          label={t('pmAddonName')}
          value={addon.name}
          onChangeText={(name) => setAddon({ ...addon, name })}
        />
        <LabeledField
          label={t('pmAddonPrice')}
          value={addon.price}
          onChangeText={(price) => setAddon({ ...addon, price })}
          keyboardType="number-pad"
        />
        <SecondaryButton
          label={t('pmAddonAdd')}
          onPress={() => void saveAddon()}
          disabled={busy || !addon.code.trim() || !addon.name.trim()}
        />
      </Card>
    </>
  );
}

const s = StyleSheet.create({
  result: { gap: space.xs, paddingTop: space.sm },
  row: {
    gap: space.xs,
    paddingVertical: space.md,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  add: { gap: space.sm, paddingTop: space.md },
  buttons: { flexDirection: 'row', alignItems: 'flex-end', gap: space.md, flexWrap: 'wrap' },
});

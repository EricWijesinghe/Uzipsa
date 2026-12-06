// 키폰·050 (M4.2, feature.call_desk, admins): the office keyphones (070) and which desk each belongs to, the 050
// numbers and what each advertises (brand, region, inflow source), and the Delphicom, Centrex and CLEANUS cards. A
// keyphone's ring-callback token is shown once, when made or replaced; its Centrex password is the developer's alone
// (step-up, never shown again).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  addDeskPhone,
  adminFeatures,
  callDeskCards,
  deskPhones,
  putVirtualNumber,
  rotateDeskCallback,
  setCentrexPassword,
  staffList,
  updateDeskPhone,
  useApi,
  virtualNumbers,
  type DeskPhone,
  type VirtualNumber,
} from '@uzipsa/api';
import { formatKoreanPhone } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { EmptyState, FilterChips, SecondaryButton, StatusPill, TextButton, Txt, light, space } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import {
  Card,
  LabeledField,
  Loaded,
  Muted,
  Reveal,
  Screen,
  str,
  ToggleRow,
  useAdmin,
  useDevLock,
  useLast,
  useRun,
} from '../kit';
import { IntegrationCard } from './integration-card';

const NONE = '';

/** The vendor's ring callback address for one keyphone: the token goes in `t`. */
export const ringUrl = (base: string, token: string) => `${base}?t=${encodeURIComponent(token)}`;

/** "광주 · 네이버" or the "설정 필요" mark for a 050 number. */
export function numberLine(
  v: VirtualNumber,
  names: { brands: Map<number, string>; sources: Map<number, string>; regions: Map<string, string> },
  unmapped: string,
) {
  const parts = [
    v.brand_id === null ? '' : (names.brands.get(v.brand_id) ?? ''),
    [v.region_code === null ? '' : (names.regions.get(v.region_code) ?? ''), v.district ?? '']
      .filter(Boolean)
      .join(' '),
    v.inflow_source_id === null ? '' : (names.sources.get(v.inflow_source_id) ?? ''),
  ].filter(Boolean);
  return v.mapped ? parts.join(' · ') : [unmapped, ...parts].join(' · ');
}

export default function CallDeskScreen() {
  const { t } = useT();
  const switches = useAdmin(['features'], adminFeatures);
  const features = switches.data;
  const [token, setToken] = useState<string | null>(null);
  const heldToken = useHeld(token);
  const cards = useAdmin(['call-desk', 'cards'], callDeskCards, features?.features?.call_desk === true);
  // Nothing loads before the switch is known: off, every call desk route answers 404.
  if (features === undefined) return <Loaded query={switches}>{() => null}</Loaded>;
  if (features.features?.call_desk !== true) return <EmptyState art message={t('clOff')} />;
  const ring = cards.data?.webhooks.centrex_ring ?? '';
  return (
    <Screen>
      {/* A new token is shown once, inside its ring address: no adding or rotating before that address is known. */}
      <Phones onToken={ring ? setToken : null} />
      <Numbers />
      <Loaded query={cards}>
        {(d) => (
          <>
            <Card title={t('cdWebhooks')}>
              <Muted>{t('cdWebhooksHint')}</Muted>
              {Object.entries(d.webhooks).map(([k, url]) => (
                // The address only: the internal name of the hook means nothing to the office.
                <Txt key={k} selectable variant="small">
                  {url}
                </Txt>
              ))}
            </Card>
            {d.cards.map((c) => (
              <IntegrationCard key={str(c.code)} card={c} webhook="" />
            ))}
          </>
        )}
      </Loaded>
      <GlassDialog
        visible={token !== null}
        title={t('cdTokenTitle')}
        body={t('cdTokenBody')}
        confirmLabel={t('cdTokenDone')}
        cancelLabel={t('close')}
        onConfirm={() => setToken(null)}
        onCancel={() => setToken(null)}
      >
        {heldToken ? <Txt selectable>{ringUrl(ring, heldToken)}</Txt> : null}
      </GlassDialog>
    </Screen>
  );
}

function Phones({ onToken }: { onToken: ((token: string) => void) | null }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const phones = useAdmin(['call-desk', 'phones'], deskPhones);
  const staff = useAdmin(['staff'], staffList).data ?? [];
  const [number, setNumber] = useState('');
  const [label, setLabel] = useState('');
  const add = async () => {
    const r = await run(() => addDeskPhone(api, { number, label }), { done: 'cSaved' });
    if (r) {
      setNumber('');
      setLabel('');
      onToken?.(r.callback_token);
    }
  };
  const people = [
    { key: NONE, label: t('cdNobody') },
    ...staff.filter((m) => m.active !== false).map((m) => ({ key: str(m.id), label: str(m.name) || str(m.email) })),
  ];
  return (
    <Card title={t('cdPhones')}>
      <Loaded query={phones}>
        {(d) =>
          d.items.length === 0 ? (
            <Muted>{t('cdNoPhones')}</Muted>
          ) : (
            <>
              {d.items.map((p) => (
                <PhoneRow key={p.id} phone={p} people={people} onToken={onToken} />
              ))}
            </>
          )
        }
      </Loaded>
      <View style={s.row}>
        <View style={s.grow}>
          <LabeledField label={t('cdPhoneNumber')} value={number} onChangeText={setNumber} keyboardType="phone-pad" />
        </View>
        <View style={s.grow}>
          <LabeledField label={t('cdPhoneLabel')} value={label} onChangeText={setLabel} maxLength={40} />
        </View>
      </View>
      <View style={s.row}>
        <SecondaryButton
          label={t('cdPhoneAdd')}
          onPress={() => void add()}
          disabled={busy || onToken === null || number.trim() === ''}
        />
      </View>
    </Card>
  );
}

function PhoneRow({
  phone: p,
  people,
  onToken,
}: {
  phone: DeskPhone;
  people: { key: string; label: string }[];
  onToken: ((token: string) => void) | null;
}) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const devLock = useDevLock();
  const [open, setOpen] = useState(false);
  const [label, setLabel] = useState(p.label);
  const [exten, setExten] = useState(p.exten ?? '');
  const [password, setPassword] = useState('');
  const save = (body: Parameters<typeof updateDeskPhone>[2]) =>
    void run(() => updateDeskPhone(api, p.id, body), { done: 'cSaved' });
  const rotate = async () => {
    const r = await run(() => rotateDeskCallback(api, p.id));
    if (r) onToken?.(r.callback_token);
  };
  return (
    <View style={s.item}>
      <View style={s.row}>
        <Txt weight="700" style={s.grow}>
          {[p.label, formatKoreanPhone(p.number), p.exten ? t('cdExten', { exten: p.exten }) : '']
            .filter(Boolean)
            .join(' · ')}
        </Txt>
        {p.active ? null : <StatusPill tone="done" label={t('cdInactive')} />}
        <TextButton label={open ? t('close') : t('cdEdit')} onPress={() => setOpen(!open)} />
      </View>
      <Muted>
        {[
          p.staff_name ? t('cdDeskOf', { name: p.staff_name }) : t('cdNobody'),
          p.password_set ? t('cdPasswordSet') : t('cdPasswordNone'),
        ].join(' · ')}
      </Muted>
      <Reveal show={open}>
        <View style={s.edit}>
          <FilterChips
            inset={0}
            options={people}
            value={p.staff_id ?? NONE}
            onChange={(id) => save({ staff_id: id })}
          />
          <View style={s.row}>
            <View style={s.grow}>
              <LabeledField label={t('cdPhoneLabel')} value={label} onChangeText={setLabel} maxLength={40} />
            </View>
            <View style={s.grow}>
              <LabeledField label={t('cdPhoneExten')} value={exten} onChangeText={setExten} keyboardType="number-pad" />
            </View>
          </View>
          <ToggleRow label={t('cdActive')} value={p.active} onChange={(active) => save({ active })} />
          <View style={s.row}>
            <SecondaryButton label={t('cdSave')} onPress={() => save({ label, exten })} disabled={busy} />
            <TextButton label={t('cdRotate')} onPress={() => void rotate()} disabled={busy || onToken === null} />
          </View>
          {devLock ? (
            <Muted>{t('cdPasswordDevOnly')}</Muted>
          ) : (
            <View style={s.row}>
              <View style={s.grow}>
                <LabeledField
                  label={t('cdPassword')}
                  value={password}
                  onChangeText={setPassword}
                  secureTextEntry
                  autoCapitalize="none"
                  maxLength={64}
                />
              </View>
              <SecondaryButton
                label={t('cdPasswordSave')}
                onPress={() =>
                  void run(() => setCentrexPassword(api, p.id, password), { done: 'cSaved' }).then(() =>
                    setPassword(''),
                  )
                }
                disabled={busy || password === ''}
              />
            </View>
          )}
        </View>
      </Reveal>
    </View>
  );
}

function Numbers() {
  const { t } = useT();
  const nums = useAdmin(['call-desk', 'numbers'], virtualNumbers);
  const [editing, setEditing] = useState<string | null>(null);
  const shownEditing = useLast(editing);
  const [fresh, setFresh] = useState('');
  return (
    <Card title={t('cdNumbers')}>
      <Loaded query={nums}>
        {(d) => {
          const names = {
            brands: new Map(d.brands.map((b) => [b.id, b.name])),
            sources: new Map(d.sources.map((b) => [b.id, b.name])),
            regions: new Map(d.regions.map((r) => [r.code, r.name])),
          };
          const blank: VirtualNumber = {
            number: shownEditing ?? '',
            brand_id: null,
            region_code: null,
            district: null,
            inflow_source_id: null,
            memo: '',
            active: true,
            mapped: false,
          };
          // The last number edited stays in the editor while it fades out.
          const current = shownEditing === null ? null : (d.items.find((v) => v.number === shownEditing) ?? blank);
          return (
            <>
              {d.items.length === 0 ? <Muted>{t('cdNoNumbers')}</Muted> : null}
              {d.items.map((v) => (
                <View key={v.number} style={s.item}>
                  <View style={s.row}>
                    <Txt weight="700" style={s.grow}>
                      {formatKoreanPhone(v.number)}
                    </Txt>
                    {v.active ? null : <StatusPill tone="done" label={t('cdInactive')} />}
                    <TextButton label={t('cdEdit')} onPress={() => setEditing(v.number)} />
                  </View>
                  <Muted>{[numberLine(v, names, t('cdUnmapped')), v.memo].filter(Boolean).join(' · ')}</Muted>
                </View>
              ))}
              <View style={s.row}>
                <View style={s.grow}>
                  <LabeledField
                    label={t('cdNumberNew')}
                    value={fresh}
                    onChangeText={setFresh}
                    keyboardType="phone-pad"
                  />
                </View>
                <SecondaryButton
                  label={t('cdEdit')}
                  onPress={() => setEditing(fresh.replace(/\D/g, ''))}
                  disabled={fresh.replace(/\D/g, '').length < 8}
                />
              </View>
              <Reveal show={editing !== null}>
                {current ? (
                  <NumberEditor
                    key={current.number}
                    v={current}
                    lists={d}
                    onDone={() => {
                      setEditing(null);
                      setFresh('');
                    }}
                  />
                ) : null}
              </Reveal>
            </>
          );
        }}
      </Loaded>
    </Card>
  );
}

function NumberEditor({
  v,
  lists,
  onDone,
}: {
  v: VirtualNumber;
  lists: {
    brands: { id: number; name: string }[];
    sources: { id: number; name: string }[];
    regions: { code: string; name: string }[];
  };
  onDone: () => void;
}) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [brand, setBrand] = useState(v.brand_id === null ? NONE : String(v.brand_id));
  const [source, setSource] = useState(v.inflow_source_id === null ? NONE : String(v.inflow_source_id));
  const [region, setRegion] = useState(v.region_code ?? NONE);
  const [district, setDistrict] = useState(v.district ?? '');
  const [memo, setMemo] = useState(v.memo);
  const [active, setActive] = useState(v.active);
  const none = { key: NONE, label: t('cdNotSet') };
  const save = async () => {
    const ok = await run(
      () =>
        putVirtualNumber(api, v.number, {
          brand_id: brand === NONE ? null : Number(brand),
          inflow_source_id: source === NONE ? null : Number(source),
          region_code: region === NONE ? null : region,
          district: district.trim() || null,
          memo: memo.trim(),
          active,
        }),
      { done: 'cSaved' },
    );
    if (ok !== undefined) onDone();
  };
  return (
    <View style={s.edit}>
      <Txt weight="700">{formatKoreanPhone(v.number)}</Txt>
      <Muted>{t('cdBrand')}</Muted>
      <FilterChips
        inset={0}
        options={[none, ...lists.brands.map((b) => ({ key: String(b.id), label: b.name }))]}
        value={brand}
        onChange={setBrand}
      />
      <Muted>{t('cdSource')}</Muted>
      <FilterChips
        inset={0}
        options={[none, ...lists.sources.map((b) => ({ key: String(b.id), label: b.name }))]}
        value={source}
        onChange={setSource}
      />
      <Muted>{t('cdRegion')}</Muted>
      <FilterChips
        inset={0}
        options={[none, ...lists.regions.map((r) => ({ key: r.code, label: r.name }))]}
        value={region}
        onChange={setRegion}
      />
      <View style={s.row}>
        <View style={s.grow}>
          <LabeledField label={t('cdDistrict')} value={district} onChangeText={setDistrict} maxLength={30} />
        </View>
        <View style={s.grow}>
          <LabeledField label={t('cdMemo')} value={memo} onChangeText={setMemo} maxLength={200} />
        </View>
      </View>
      <ToggleRow label={t('cdActive')} value={active} onChange={setActive} />
      <View style={s.row}>
        <SecondaryButton label={t('cdNumberSave')} onPress={() => void save()} disabled={busy} />
        <TextButton label={t('cancel')} onPress={onDone} color={light.inkMuted} />
      </View>
    </View>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1, minWidth: 0 },
  row: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  item: {
    gap: space.xs,
    paddingVertical: space.md,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  edit: { gap: space.sm, paddingTop: space.sm },
});

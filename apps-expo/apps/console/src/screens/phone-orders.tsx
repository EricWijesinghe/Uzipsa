// 전화 주문 (feature.phone_orders): staff book a phone call. The customer is found by phone or made a guest who has
// never signed in; the booking starts as a consultation with the office's brand, inflow source, tags and a first note.
// Admins keep the brand, source and tag lists below the form (rows are switched off, never deleted).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  addOfficeListItem,
  adminServices,
  createPhoneOrder,
  officeLists,
  setOfficeListItemActive,
  useApi,
  useSession,
  type OfficeListItem,
  type OfficeListKind,
  type PhoneOrderInput,
} from '@uzipsa/api';
import { isMobile, phoneDigits } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { CheckRow, FilterChips, PrimaryButton, SecondaryButton, Txt, light, space, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Screen, ToggleRow, toInt, useAdmin, useRun, useWide } from '../kit';
import { isAdmin } from '../nav';

export interface PhoneOrderForm {
  phone: string;
  name: string;
  service: string;
  date: string;
  hour: string;
  road: string;
  detail: string;
  area: string;
  house: string;
  slot: string;
  brand: number | null;
  source: number | null;
  tags: number[];
  estimate: string;
  note: string;
}

export const emptyForm = (date: string): PhoneOrderForm => ({
  phone: '',
  name: '',
  service: '',
  date,
  hour: '10',
  road: '',
  detail: '',
  area: '',
  house: '',
  slot: '',
  brand: null,
  source: null,
  tags: [],
  estimate: '',
  note: '',
});

/** The request body, or the message key of the first field to fix. The server checks everything again. */
export function phoneOrderBody(f: PhoneOrderForm): { body: PhoneOrderInput } | { error: MessageKey } {
  const digits = phoneDigits(f.phone);
  // A +82 number is the same mobile number the customer signs in with; "+82 010 ..." keeps its own leading zero.
  const phone = digits.startsWith('82') ? `0${digits.slice(2).replace(/^0/, '')}` : digits;
  if (!isMobile(phone)) return { error: 'phnErrPhone' };
  if (f.service === '') return { error: 'phnErrService' };
  if (!/^\d{4}-\d{2}-\d{2}$/.test(f.date.trim())) return { error: 'phnErrDate' };
  const hour = toInt(f.hour);
  if (hour === null || hour < 0 || hour > 23) return { error: 'phnErrHour' };
  if (f.road.trim() === '') return { error: 'phnErrAddress' };
  const area = f.area.trim() === '' ? null : Number(f.area.trim());
  if (area !== null && !(area > 0 && area <= 1000)) return { error: 'phnErrArea' };
  const estimate = f.estimate.trim() === '' ? null : toInt(f.estimate);
  if (estimate !== null && estimate < 0) return { error: 'phnErrEstimate' };
  if (f.estimate.trim() !== '' && estimate === null) return { error: 'phnErrEstimate' };
  return {
    body: {
      phone,
      name: f.name.trim(),
      service_code: f.service,
      visit_date: f.date.trim(),
      start_hour: hour,
      road_address: f.road.trim(),
      detail: f.detail.trim(),
      area_pyeong: area,
      house_state: (f.house || null) as PhoneOrderInput['house_state'],
      time_slot: (f.slot || null) as PhoneOrderInput['time_slot'],
      brand_id: f.brand,
      inflow_source_id: f.source,
      tag_ids: f.tags,
      note: f.note.trim(),
      estimate,
    },
  };
}

/** Tomorrow in Korea as YYYY-MM-DD: most calls book a later day. */
export function tomorrowKst(now = new Date()): string {
  return new Date(now.getTime() + (9 + 24) * 3600_000).toISOString().slice(0, 10);
}

const HOUSE: readonly { key: string; label: MessageKey }[] = [
  { key: '', label: 'phnNone' },
  { key: 'new', label: 'phnHouseNew' },
  { key: 'old', label: 'phnHouseOld' },
  { key: 'occupied', label: 'phnHouseOccupied' },
];
const SLOTS: readonly { key: string; label: MessageKey }[] = [
  { key: '', label: 'phnNone' },
  { key: 'morning', label: 'phnSlotMorning' },
  { key: 'afternoon', label: 'phnSlotAfternoon' },
  { key: 'between', label: 'phnSlotBetween' },
  { key: 'any', label: 'phnSlotAny' },
];

export default function PhoneOrdersScreen() {
  const { role } = useSession();
  return (
    <Screen>
      <OrderForm />
      {isAdmin(role) ? <ListsCard /> : null}
    </Screen>
  );
}

/** Single choice among the active rows, "없음" first. */
function Pick({
  items,
  value,
  onChange,
}: {
  items: OfficeListItem[];
  value: number | null;
  onChange: (id: number | null) => void;
}) {
  const { t } = useT();
  const wide = useWide();
  const options = [
    { key: '', label: t('phnNone') },
    ...items.filter((i) => i.active).map((i) => ({ key: String(i.id), label: i.name })),
  ];
  return (
    <FilterChips
      inset={0}
      wrap={wide}
      options={options}
      value={value === null ? '' : String(value)}
      onChange={(k) => onChange(k ? Number(k) : null)}
    />
  );
}

function OrderForm() {
  const { t, service } = useT();
  const api = useApi();
  const toast = useToast();
  const wide = useWide();
  const { run, busy } = useRun();
  const [f, setF] = useState<PhoneOrderForm>(() => emptyForm(tomorrowKst()));
  const set = (p: Partial<PhoneOrderForm>) => setF((cur) => ({ ...cur, ...p }));
  const services = useAdmin(['services'], adminServices);
  const lists = useAdmin(['office-lists'], officeLists);
  const submit = async () => {
    const out = phoneOrderBody(f);
    if ('error' in out) {
      toast(t(out.error));
      return;
    }
    const made = await run(() => createPhoneOrder(api, out.body));
    if (made) {
      toast(t(made.customer.new ? 'phnDoneGuest' : 'phnDone', { number: made.booking.number }));
      setF(emptyForm(f.date));
    }
  };
  return (
    <>
      <Card title={t('phnCustomer')}>
        <LabeledField
          label={t('phnPhone')}
          value={f.phone}
          onChangeText={(phone) => set({ phone })}
          keyboardType="phone-pad"
          hint={t('phnPhoneHint')}
        />
        <LabeledField label={t('phnName')} value={f.name} onChangeText={(name) => set({ name })} />
      </Card>
      <Card title={t('phnVisit')}>
        <Txt variant="label" color={light.inkSoft}>
          {t('phnService')}
        </Txt>
        <FilterChips
          inset={0}
          wrap={wide}
          options={(services.data ?? []).map((sv) => ({ key: sv.code, label: service(sv.code) }))}
          value={f.service}
          onChange={(code) => set({ service: code })}
        />
        <View style={s.pair}>
          <View style={s.grow}>
            <LabeledField
              label={t('phnDate')}
              value={f.date}
              onChangeText={(date) => set({ date })}
              placeholder="2026-12-24"
            />
          </View>
          <View style={s.grow}>
            <LabeledField
              label={t('phnHour')}
              value={f.hour}
              onChangeText={(hour) => set({ hour })}
              keyboardType="number-pad"
            />
          </View>
        </View>
        <Txt variant="label" color={light.inkSoft}>
          {t('phnSlot')}
        </Txt>
        <FilterChips
          inset={0}
          wrap={wide}
          options={SLOTS.map((o) => ({ key: o.key, label: t(o.label) }))}
          value={f.slot}
          onChange={(slot) => set({ slot })}
        />
        <LabeledField label={t('phnRoad')} value={f.road} onChangeText={(road) => set({ road })} />
        <LabeledField label={t('phnDetail')} value={f.detail} onChangeText={(detail) => set({ detail })} />
        <LabeledField
          label={t('phnArea')}
          value={f.area}
          onChangeText={(area) => set({ area })}
          keyboardType="decimal-pad"
        />
        <Txt variant="label" color={light.inkSoft}>
          {t('phnHouse')}
        </Txt>
        <FilterChips
          inset={0}
          wrap={wide}
          options={HOUSE.map((o) => ({ key: o.key, label: t(o.label) }))}
          value={f.house}
          onChange={(house) => set({ house })}
        />
      </Card>
      <Card title={t('phnOffice')}>
        <Loaded query={lists}>
          {(l) => (
            <View style={s.stack}>
              <Txt variant="label" color={light.inkSoft}>
                {t('phnBrand')}
              </Txt>
              <Pick items={l.brands} value={f.brand} onChange={(brand) => set({ brand })} />
              <Txt variant="label" color={light.inkSoft}>
                {t('phnSource')}
              </Txt>
              <Pick items={l.sources} value={f.source} onChange={(source) => set({ source })} />
              <TagChecks items={l.tags} value={f.tags} onChange={(tags) => set({ tags })} />
            </View>
          )}
        </Loaded>
        <LabeledField
          label={t('phnEstimate')}
          value={f.estimate}
          onChangeText={(estimate) => set({ estimate })}
          keyboardType="number-pad"
        />
        <LabeledField
          label={t('phnNote')}
          value={f.note}
          onChangeText={(note) => set({ note })}
          multiline
          maxLength={2000}
        />
      </Card>
      <View style={s.end}>
        <PrimaryButton compact label={t('phnSubmit')} onPress={() => void submit()} busy={busy} />
      </View>
    </>
  );
}

/** One checkbox per active tag; a switched-off tag already chosen stays visible so it can be taken off. */
export function TagChecks({
  items,
  value,
  onChange,
}: {
  items: OfficeListItem[];
  value: number[];
  onChange: (ids: number[]) => void;
}) {
  const { t } = useT();
  const shown = items.filter((i) => i.active || value.includes(i.id));
  return (
    <View style={s.stack}>
      <Txt variant="label" color={light.inkSoft}>
        {t('phnTags')}
      </Txt>
      {shown.length === 0 ? <Muted>{t('phnTagsEmpty')}</Muted> : null}
      {shown.map((tag) => (
        <CheckRow
          key={tag.id}
          label={tag.name}
          checked={value.includes(tag.id)}
          onChange={(on) => onChange(on ? [...value, tag.id] : value.filter((v) => v !== tag.id))}
        />
      ))}
    </View>
  );
}

const KINDS: readonly { kind: OfficeListKind; label: MessageKey }[] = [
  { kind: 'brands', label: 'phnBrand' },
  { kind: 'sources', label: 'phnSource' },
  { kind: 'tags', label: 'phnTags' },
];

/** Admin: add a name to a list, switch rows off and on. */
function ListsCard() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [kind, setKind] = useState<OfficeListKind>('brands');
  const [name, setName] = useState('');
  const lists = useAdmin(['office-lists'], officeLists);
  const add = async () => {
    if (name.trim() === '') return;
    if ((await run(() => addOfficeListItem(api, kind, name.trim()), { done: 'cSaved' })) !== undefined) setName('');
  };
  return (
    <Card title={t('phnListsTitle')}>
      <Muted>{t('phnListsHint')}</Muted>
      <FilterChips
        inset={0}
        options={KINDS.map((k) => ({ key: k.kind, label: t(k.label) }))}
        value={kind}
        onChange={setKind}
      />
      <View style={s.pair}>
        <View style={s.grow}>
          <LabeledField
            label={t('phnListName')}
            value={name}
            onChangeText={setName}
            maxLength={40}
            onSubmitEditing={() => void add()}
          />
        </View>
        <View style={s.bottom}>
          <SecondaryButton label={t('phnListAdd')} onPress={() => void add()} disabled={busy || name.trim() === ''} />
        </View>
      </View>
      <Loaded query={lists}>
        {(l) => (
          <View>
            {l[kind].length === 0 ? <Muted>{t('emptyList')}</Muted> : null}
            {l[kind].map((item) => (
              <ToggleRow
                key={item.id}
                label={item.name}
                value={item.active}
                disabled={busy}
                onChange={(on) => void run(() => setOfficeListItemActive(api, kind, item.id, on), { done: 'cSaved' })}
              />
            ))}
          </View>
        )}
      </Loaded>
    </Card>
  );
}

const s = StyleSheet.create({
  pair: { flexDirection: 'row', gap: space.md, flexWrap: 'wrap' },
  grow: { flex: 1, minWidth: 160 },
  bottom: { justifyContent: 'flex-end' },
  stack: { gap: space.sm },
  end: { alignSelf: 'flex-end' },
});

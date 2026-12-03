// 서비스 가격 (k08): four tabs (가격, 상품 묶음, 시간대별 수용량, 취소 정책) and 고급 설정 (견적 산정식, 피크 요금,
// 품질 기준) opened in place with a back row. 샘플 데이터 is not part of V1.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminServices,
  createService,
  isApiError,
  getCancelPolicy,
  getPricingRule,
  getSlotCapacity,
  putCancelPolicy,
  putPricingRule,
  putSlotCapacity,
  updateService,
  useApi,
  useSession,
  type Json,
  type PricingRule,
} from '@uzipsa/api';
import { hourLabel, visitHours, type Pricing, type Service } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { FilterChips, ListRow, PrimaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import {
  Card,
  DialogScroll,
  LabeledField,
  Loaded,
  localized,
  Muted,
  Screen,
  str,
  toInt,
  ToggleRow,
  useAdmin,
  useRun,
  useWide,
} from '../kit';
import { isAdmin } from '../nav';
import { IconPicker } from '../icon-picker';
import { GroupsTab } from './pricing-groups';

type Tab = 'prices' | 'groups' | 'capacity' | 'cancel';
const TABS: { key: Tab; label: MessageKey }[] = [
  { key: 'prices', label: 'cPricing' },
  { key: 'groups', label: 'cgTabGroups' },
  { key: 'capacity', label: 'cSlotCapacity' },
  { key: 'cancel', label: 'cTabCancelPolicy' },
];

export type AdminService = Service & { active?: boolean; sort_order?: number };

export default function PricingScreen() {
  const { t } = useT();
  const [tab, setTab] = useState<Tab>('prices');
  const [advanced, setAdvanced] = useState<PricingRule | 'menu' | null>(null);
  const wide = useWide();
  if (advanced) return <Advanced open={advanced} onOpen={setAdvanced} />;
  return (
    <View style={s.grow}>
      {/* On a phone 고급 설정 gets its own line under the tabs, so it never covers a tab chip. */}
      <View style={[s.tabs, wide ? null : s.tabsNarrow]}>
        <View style={wide ? s.tabChips : null}>
          <FilterChips options={TABS.map((x) => ({ key: x.key, label: t(x.label) }))} value={tab} onChange={setTab} />
        </View>
        <View style={wide ? null : s.advancedNarrow}>
          <TextButton label={t('cCatalogAdvanced')} onPress={() => setAdvanced('menu')} />
        </View>
      </View>
      {tab === 'prices' ? (
        <PricesTab />
      ) : tab === 'groups' ? (
        <GroupsTab />
      ) : tab === 'capacity' ? (
        <CapacityTab />
      ) : (
        <CancelTab />
      )}
    </View>
  );
}

// ---- 가격 ----

/** Price fields of one service as typed: `price`/`minutes` for fixed, `p<i>`/`m<i>` per unit row. */
export type PriceTexts = Record<string, string>;

export function priceTexts(p: Pricing): PriceTexts {
  const out: PriceTexts = { price: str(p.price), minutes: str(p.minutes) };
  (p.units ?? []).forEach((u, i) => {
    out[`p${i}`] = str(u.price);
    out[`m${i}`] = str(u.minutes);
  });
  return out;
}

/** The pricing to save from the typed fields; null when a number is missing. Counts keep their extra rules. */
export function pricingFrom(p: Pricing, texts: PriceTexts): Pricing | null {
  const n = (k: string) => toInt(texts[k] ?? '');
  if (p.type === 'fixed') {
    const price = n('price');
    const minutes = n('minutes');
    return price === null || minutes === null || price < 0 || minutes < 0 ? null : { type: 'fixed', price, minutes };
  }
  if (p.type === 'unit' || p.type === 'counts') {
    const units = (p.units ?? []).map((u, i) => ({ ...u, price: n(`p${i}`), minutes: n(`m${i}`) }));
    if (units.some((u) => u.price === null || u.minutes === null || u.price < 0 || u.minutes < 0)) return null;
    return { ...p, units: units as Pricing['units'] };
  }
  return { type: 'quote' };
}

/** `content` with `icon` set, or with no icon key at all for ''. */
const withIcon = (content: Record<string, unknown>, icon: string) => {
  const rest = Object.fromEntries(Object.entries(content).filter(([k]) => k !== 'icon'));
  return icon ? { ...rest, icon } : rest;
};

/** The card texts the website shows (content.name / content.desc), one field per language; a plain string is Korean. */
export type CardTexts = { name_ko: string; name_en: string; desc_ko: string; desc_en: string };
const textIn = (v: unknown, lang: 'ko' | 'en') =>
  typeof v === 'string' ? (lang === 'ko' ? v : '') : str((v as Record<string, unknown> | null)?.[lang]);
export const cardTexts = (content: Json | undefined): CardTexts => ({
  name_ko: textIn(content?.name, 'ko'),
  name_en: textIn(content?.name, 'en'),
  desc_ko: textIn(content?.desc, 'ko'),
  desc_en: textIn(content?.desc, 'en'),
});

/** Content with the card texts written back; an empty language is left out and an empty text removes its key. */
export function withCardTexts(content: Json, t: CardTexts): Json {
  const out: Json = { ...content };
  for (const key of ['name', 'desc'] as const) {
    const langs = Object.fromEntries(
      (['ko', 'en'] as const).map((l) => [l, t[`${key}_${l}`].trim()] as const).filter(([, v]) => v !== ''),
    );
    if (Object.keys(langs).length) out[key] = langs;
    else delete out[key];
  }
  return out;
}

/** PUT body: the service as it was, with the new pricing, active flag, (when given) icon ('' clears it) and card texts. */
export const serviceBody = (
  sv: AdminService,
  pricing: Pricing,
  active: boolean,
  icon?: string,
  texts?: CardTexts,
): Json => {
  const content = icon === undefined ? (sv.content ?? {}) : withIcon(sv.content ?? {}, icon);
  return {
    pricing,
    needs_preparation: sv.needs_preparation ?? false,
    max_pyeong: sv.max_pyeong ?? null,
    content: texts ? withCardTexts(content, texts) : content,
    active,
    sort_order: sv.sort_order ?? 100,
  };
};

export const SERVICE_CODE = /^[a-z][a-z0-9_]{1,39}$/;

/** POST body for a new service: fixed price or priced after a visit. Null when the code or price is not valid. */
export function newServiceBody(f: {
  code: string;
  name: string;
  quote: boolean;
  price: string;
  minutes: string;
  icon?: string;
}): Json | null {
  const code = f.code.trim();
  const name = f.name.trim();
  if (!SERVICE_CODE.test(code) || name === '') return null;
  const pricing = f.quote ? { type: 'quote' } : pricingFrom({ type: 'fixed' }, { price: f.price, minutes: f.minutes });
  if (!pricing) return null;
  return {
    code,
    pricing,
    needs_preparation: false,
    max_pyeong: null,
    content: f.icon ? { name, icon: f.icon } : { name },
    active: true,
    sort_order: 100,
  };
}

function PricesTab() {
  const { t, won, service, lang } = useT();
  const { role } = useSession();
  const services = useAdmin(['services'], (api) => adminServices(api) as Promise<AdminService[]>);
  const [editing, setEditing] = useState<AdminService | null>(null);
  const [creating, setCreating] = useState(false);
  const editingHeld = useHeld(editing);
  const creatingHeld = useHeld(creating || null);
  const summary = (p: Pricing) =>
    p.type === 'fixed'
      ? won(p.price ?? 0)
      : p.type === 'quote'
        ? t('cgPriceQuote')
        : (p.units ?? []).map((u) => won(u.price)).join(' / ');
  return (
    <Screen>
      {isAdmin(role) ? <PrimaryButton compact label={t('cgNewService')} onPress={() => setCreating(true)} /> : null}
      <Loaded query={services}>
        {(rows) => (
          <Card>
            {rows.map((sv) => (
              <ListRow
                inset={0}
                key={sv.code}
                title={localized(sv.content?.name, lang) || service(sv.code)}
                subtitle={`${summary(sv.pricing)}${sv.active === false ? ` · ${t('cgArchived')}` : ''}`}
                onPress={() => setEditing(sv)}
              />
            ))}
          </Card>
        )}
      </Loaded>
      {editingHeld ? (
        <ServiceDialog
          key={editingHeld.code}
          visible={editing !== null}
          sv={editingHeld}
          onClose={() => setEditing(null)}
        />
      ) : null}
      {creatingHeld ? <NewServiceDialog visible={creating} onClose={() => setCreating(false)} /> : null}
    </Screen>
  );
}

function ServiceDialog({ visible, sv, onClose }: { visible: boolean; sv: AdminService; onClose: () => void }) {
  const { t, service, unit } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [texts, setTexts] = useState(() => priceTexts(sv.pricing));
  const [active, setActive] = useState(sv.active !== false);
  const [icon, setIcon] = useState(typeof sv.content?.icon === 'string' ? sv.content.icon : '');
  const [card, setCard] = useState(() => cardTexts(sv.content));
  const cardField = (k: keyof CardTexts, label: string) => (
    <LabeledField key={k} label={label} value={card[k]} onChangeText={(v) => setCard({ ...card, [k]: v })} />
  );
  const field = (k: string, label: string) => (
    <LabeledField
      key={k}
      label={label}
      value={texts[k] ?? ''}
      onChangeText={(v) => setTexts({ ...texts, [k]: v })}
      keyboardType="number-pad"
    />
  );
  const save = async () => {
    const pricing = pricingFrom(sv.pricing, texts);
    if (!pricing) return toast(t('cgServiceInvalid'));
    const ok = await run(() => updateService(api, sv.code, serviceBody(sv, pricing, active, icon, card)), {
      done: 'cSaved',
    });
    if (ok !== undefined) onClose();
  };
  const p = sv.pricing;
  return (
    <GlassDialog
      visible={visible}
      title={service(sv.code)}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      onConfirm={() => void save()}
      onCancel={onClose}
      busy={busy}
    >
      <DialogScroll>
        <ToggleRow label={t('cActive')} hint={t('cgArchiveHint')} value={active} onChange={setActive} />
        <Muted>{t('cgSvcTextsHint')}</Muted>
        {cardField('name_ko', t('cgSvcNameKo'))}
        {cardField('name_en', t('cgSvcNameEn'))}
        {cardField('desc_ko', t('cgSvcDescKo'))}
        {cardField('desc_en', t('cgSvcDescEn'))}
        {p.type === 'fixed' ? [field('price', t('listPrice')), field('minutes', t('cMinutes'))] : null}
        {p.type === 'unit' || p.type === 'counts'
          ? (p.units ?? []).map((u, i) => (
              <View key={i} style={s.unitRow}>
                <Txt style={s.unitLabel}>{unit(u.label_key)}</Txt>
                <View style={s.grow}>{field(`p${i}`, t('listPrice'))}</View>
                <View style={s.grow}>{field(`m${i}`, t('cMinutes'))}</View>
              </View>
            ))
          : null}
        {p.type === 'quote' ? <Muted>{t('cgPriceQuote')}</Muted> : null}
        <IconPicker value={icon} fallback={`svc_${sv.code}`} name={service(sv.code)} onChange={setIcon} />
      </DialogScroll>
    </GlassDialog>
  );
}

function NewServiceDialog({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [f, setF] = useState({ code: '', name: '', quote: false, price: '', minutes: '', icon: '' });
  const save = async () => {
    const body = newServiceBody(f);
    if (!body) return toast(t('cgServiceInvalid'));
    const ok = await run(() => createService(api, body), {
      done: 'cgServiceCreated',
      failure: (e) => (isApiError(e, 'service_exists') ? t('cgCodeTaken') : null),
    });
    if (ok !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('cgNewServiceTitle')}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      onConfirm={() => void save()}
      onCancel={onClose}
      busy={busy}
    >
      <DialogScroll>
        <LabeledField
          label={t('cgServiceCode')}
          hint={t('cgServiceCodeHint')}
          value={f.code}
          onChangeText={(code) => setF({ ...f, code })}
          autoCapitalize="none"
        />
        <LabeledField label={t('cgServiceName')} value={f.name} onChangeText={(name) => setF({ ...f, name })} />
        <FilterChips
          inset={0}
          options={[
            { key: 'fixed', label: t('cgPriceFixed') },
            { key: 'quote', label: t('cgPriceQuote') },
          ]}
          value={f.quote ? 'quote' : 'fixed'}
          onChange={(k) => setF({ ...f, quote: k === 'quote' })}
        />
        {f.quote ? null : (
          <>
            <LabeledField
              label={t('listPrice')}
              value={f.price}
              onChangeText={(price) => setF({ ...f, price })}
              keyboardType="number-pad"
            />
            <LabeledField
              label={t('cMinutes')}
              value={f.minutes}
              onChangeText={(minutes) => setF({ ...f, minutes })}
              keyboardType="number-pad"
            />
          </>
        )}
        <IconPicker
          value={f.icon}
          fallback={SERVICE_CODE.test(f.code.trim()) ? `svc_${f.code.trim()}` : 'svc_whole_home'}
          name={f.name || t('cgNewServiceTitle')}
          onChange={(icon) => setF({ ...f, icon })}
        />
      </DialogScroll>
    </GlassDialog>
  );
}

// ---- 시간대별 수용량 ----

/** `[[hour, cap|null]]` from the typed fields; an empty field means no limit. */
export const capacityBody = (texts: Record<number, string>): [number, number | null][] =>
  Object.entries(texts).map(([h, v]) => [Number(h), toInt(v)]);

function CapacityTab() {
  const caps = useAdmin(['slot-capacity'], getSlotCapacity);
  return (
    <Screen>
      <Loaded query={caps}>{(rows) => <CapacityForm rows={rows} />}</Loaded>
    </Screen>
  );
}

function CapacityForm({ rows }: { rows: [number, number | null][] }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  // An empty answer means every hour is unlimited: offer the visit hours to set limits on.
  const start = rows.length > 0 ? rows : visitHours().map((h) => [h, null] as [number, null]);
  const [texts, setTexts] = useState<Record<number, string>>(() =>
    Object.fromEntries(start.map(([h, c]) => [h, str(c)])),
  );
  return (
    <Card>
      <Muted>{t('cSlotCapacityHint')}</Muted>
      {Object.keys(texts).map((h) => (
        <LabeledField
          key={h}
          label={hourLabel(Number(h), lang)}
          placeholder={t('cUnlimited')}
          value={texts[Number(h)] ?? ''}
          onChangeText={(v) => setTexts({ ...texts, [h]: v })}
          keyboardType="number-pad"
        />
      ))}
      <PrimaryButton
        compact
        label={t('save')}
        busy={busy}
        onPress={() => void run(() => putSlotCapacity(api, capacityBody(texts)), { done: 'cSaved' })}
      />
    </Card>
  );
}

// ---- 취소 정책 ----

export interface PolicyTexts {
  tiers: { days: string; percent: string }[];
  minFee: string;
  reschedule: string;
}

export function policyTexts(data: Json): PolicyTexts {
  const p = (data.policy ?? {}) as {
    tiers?: { min_days: number; percent: number | null }[];
    min_fee?: number;
    reschedule_min_days?: number;
  };
  return {
    tiers: (p.tiers ?? []).map((x) => ({ days: str(x.min_days), percent: str(x.percent) })),
    minFee: str(p.min_fee ?? 0),
    reschedule: str(p.reschedule_min_days ?? 2),
  };
}

/** PUT body; an empty percent means the app cannot cancel in that tier. */
export const policyBody = (p: PolicyTexts): Json => ({
  tiers: p.tiers.map((x) => ({
    min_days: toInt(x.days) ?? 0,
    percent: x.percent.trim() === '' ? null : toInt(x.percent),
  })),
  min_fee: toInt(p.minFee) ?? 0,
  reschedule_min_days: toInt(p.reschedule) ?? 2,
});

function CancelTab() {
  const policy = useAdmin(['cancel-policy'], getCancelPolicy);
  return (
    <Screen>
      <Loaded query={policy}>{(data) => <PolicyForm data={data} />}</Loaded>
    </Screen>
  );
}

function PolicyForm({ data }: { data: Json }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [p, setP] = useState(() => policyTexts(data));
  const setTier = (i: number, patch: Partial<PolicyTexts['tiers'][number]>) =>
    setP({ ...p, tiers: p.tiers.map((x, j) => (j === i ? { ...x, ...patch } : x)) });
  return (
    <Card>
      {data.is_default ? <Txt color={light.brand}>{t('cPolicyDefaultBanner')}</Txt> : null}
      <Muted>{t('cPolicyHint')}</Muted>
      {p.tiers.map((x, i) => (
        <View key={i} style={s.unitRow}>
          <View style={s.grow}>
            <LabeledField
              label={t('cPolicyDaysBefore')}
              value={x.days}
              onChangeText={(days) => setTier(i, { days })}
              keyboardType="number-pad"
            />
          </View>
          <View style={s.grow}>
            <LabeledField
              label={t('cPolicyPercent')}
              value={x.percent}
              onChangeText={(percent) => setTier(i, { percent })}
              keyboardType="number-pad"
            />
          </View>
        </View>
      ))}
      <LabeledField
        label={t('cPolicyMinFee')}
        value={p.minFee}
        onChangeText={(minFee) => setP({ ...p, minFee })}
        keyboardType="number-pad"
      />
      <LabeledField
        label={t('cPolicyReschedule')}
        value={p.reschedule}
        onChangeText={(reschedule) => setP({ ...p, reschedule })}
        keyboardType="number-pad"
      />
      <PrimaryButton
        compact
        label={t('save')}
        busy={busy}
        onPress={() => void run(() => putCancelPolicy(api, policyBody(p)), { done: 'cSaved' })}
      />
    </Card>
  );
}

// ---- 고급 설정 ----

export interface RuleField {
  key: string;
  label: MessageKey;
  /** Stored in basis points, typed as a percent. */
  percent?: boolean;
  /** On/off switch. */
  toggle?: boolean;
}

/** Fields of each advanced rule. The quote formula's deposit ratio is left out: V1 is paid in full. */
export const RULE_FIELDS: Record<PricingRule, RuleField[]> = {
  'quote-formula': [
    { key: 'base_studio', label: 'f_base_studio' },
    { key: 'base_one_and_half', label: 'f_base_one_and_half' },
    { key: 'base_two_rooms', label: 'f_base_two_rooms' },
    { key: 'base_three_rooms', label: 'f_base_three_rooms' },
    { key: 'base_four_plus', label: 'f_base_four_plus' },
    { key: 'per_extra_bathroom', label: 'f_per_extra_bathroom' },
    { key: 'per_balcony', label: 'f_per_balcony' },
    { key: 'duplex', label: 'f_duplex' },
    { key: 'no_elevator_high_floor', label: 'f_no_elevator_high_floor' },
    { key: 'ac_addon_discount_bps', label: 'f_ac_addon_discount_bps' },
  ],
  'peak-pricing': [
    { key: 'weekend_bps', label: 'cgPeakWeekend', percent: true },
    { key: 'public_holiday_bps', label: 'cgPeakHoliday', percent: true },
    { key: 'lunar_period_bps', label: 'cgPeakLunar', percent: true },
    { key: 'evening_bps', label: 'cgPeakEvening', percent: true },
    { key: 'max_bps', label: 'cgPeakMax', percent: true },
    { key: 'evening_start_hour', label: 'cgPeakEveningFrom' },
    { key: 'evening_end_hour', label: 'cgPeakEveningTo' },
    { key: 'apply_to_fixed', label: 'cgPeakFixedScope', toggle: true },
  ],
  'quality-thresholds': [
    { key: 'warning_below', label: 'cgQualityWarning' },
    { key: 'pause_below', label: 'cgQualityPause' },
  ],
};

const RULE_TITLES: Record<PricingRule, MessageKey> = {
  'quote-formula': 'cFormula',
  'peak-pricing': 'cgTabPeak',
  'quality-thresholds': 'cgTabQuality',
};

/** 1250 bps -> "12.5". */
export const bpsToPct = (bps: number) => String(bps / 100);
/** "12.5" -> 1250; null when not a number. */
export function pctToBps(text: string): number | null {
  const v = text.trim();
  return /^\d+(\.\d+)?$/.test(v) ? Math.round(Number(v) * 100) : null;
}

export function ruleTexts(fields: RuleField[], data: Json): Record<string, string | boolean> {
  return Object.fromEntries(
    fields.map((f) => {
      const v = data[f.key];
      if (f.toggle) return [f.key, v === true];
      return [f.key, f.percent && typeof v === 'number' ? bpsToPct(v) : str(v)];
    }),
  );
}

/** The loaded rule with the typed values over it (unknown keys kept); null when a number does not parse. */
export function ruleBody(fields: RuleField[], data: Json, texts: Record<string, string | boolean>): Json | null {
  const out: Json = { ...data };
  for (const f of fields) {
    const v = texts[f.key];
    if (f.toggle) {
      out[f.key] = v === true;
      continue;
    }
    const n = f.percent ? pctToBps(String(v ?? '')) : toInt(String(v ?? ''));
    if (n === null) return null;
    out[f.key] = n;
  }
  return out;
}

function Advanced({ open, onOpen }: { open: PricingRule | 'menu'; onOpen: (o: PricingRule | 'menu' | null) => void }) {
  const { t } = useT();
  return (
    <Screen>
      <View style={s.start}>
        <TextButton label={`‹ ${t('back')}`} onPress={() => onOpen(open === 'menu' ? null : 'menu')} />
      </View>
      {open === 'menu' ? (
        <Card title={t('cCatalogAdvanced')}>
          {(Object.keys(RULE_TITLES) as PricingRule[]).map((r) => (
            <ListRow inset={0} key={r} title={t(RULE_TITLES[r])} onPress={() => onOpen(r)} />
          ))}
        </Card>
      ) : (
        <RuleScreen rule={open} />
      )}
    </Screen>
  );
}

function RuleScreen({ rule }: { rule: PricingRule }) {
  const data = useAdmin(['rule', rule], (api) => getPricingRule(api, rule));
  return <Loaded query={data}>{(d) => <RuleForm rule={rule} data={d} />}</Loaded>;
}

function RuleForm({ rule, data }: { rule: PricingRule; data: Json }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const fields = RULE_FIELDS[rule];
  const [texts, setTexts] = useState(() => ruleTexts(fields, data));
  const save = () => {
    const body = ruleBody(fields, data, texts);
    if (!body) return toast(t('cgCodeInvalid'));
    void run(() => putPricingRule(api, rule, body), { done: 'cSaved' });
  };
  return (
    <Card title={t(RULE_TITLES[rule])}>
      {rule === 'peak-pricing' ? <Muted>{t('cgPeakHint')}</Muted> : null}
      {rule === 'quality-thresholds' ? <Muted>{t('cgQualityHint')}</Muted> : null}
      {fields.map((f) =>
        f.toggle ? (
          <ToggleRow
            key={f.key}
            label={t(f.label)}
            hint={t('cgPeakFixedScopeHint')}
            value={texts[f.key] === true}
            onChange={(v) => setTexts({ ...texts, [f.key]: v })}
          />
        ) : (
          <LabeledField
            key={f.key}
            label={t(f.label)}
            value={String(texts[f.key] ?? '')}
            onChangeText={(v) => setTexts({ ...texts, [f.key]: v })}
            keyboardType={f.percent ? 'decimal-pad' : 'number-pad'}
          />
        ),
      )}
      <PrimaryButton compact label={t('save')} busy={busy} onPress={save} />
    </Card>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1 },
  // minWidth 0 lets the chip row shrink and scroll on a phone instead of running under 고급 설정.
  tabChips: { flex: 1, minWidth: 0 },
  tabs: { flexDirection: 'row', alignItems: 'center', paddingRight: space.lg, backgroundColor: light.surface },
  tabsNarrow: { flexDirection: 'column', alignItems: 'stretch', paddingRight: 0 },
  advancedNarrow: { alignSelf: 'flex-end', paddingRight: space.md, marginTop: -space.xs },
  start: { alignSelf: 'flex-start' },
  unitRow: { flexDirection: 'row', alignItems: 'flex-end', gap: space.sm },
  unitLabel: { width: 110 },
});

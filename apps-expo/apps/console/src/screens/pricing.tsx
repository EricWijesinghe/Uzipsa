// 서비스 가격 (k08, design v1.9): underline tabs 가격 · 상품 묶음 · 시간대별 수용량 · 취소 정책 (· 서비스 지역, M26.3), 새 상품 on the tab row
// and 고급 설정, which opens the formula, peak and quality settings in place of the tabs (k08e). The 가격 tab is a
// table: service, pricing type, estimated price, duration and the 판매 switch; a row opens the price dialog (k08a, or
// k08g for services priced from the customer's answers), 새 상품 the new product dialog (k08f).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminServiceGroups,
  adminServices,
  createService,
  isApiError,
  updateService,
  updateServiceGroup,
  useApi,
  useSession,
  type Json,
} from '@uzipsa/api';
import type { Pricing, Service, ServiceGroup } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import {
  Field,
  FilterChips,
  Icon,
  PrimaryButton,
  SecondaryButton,
  TextButton,
  Txt,
  light,
  space,
  useToast,
} from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import {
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
} from '../kit';
import { IconPicker } from '../icon-picker';
import { isAdmin } from '../nav';
import { groupBody, groupDraft, GroupsTab } from './pricing-groups';
import { AreasTab } from './pricing-areas';
import { Advanced, CancelTab, CapacityTab } from './pricing-more';
import { CellSwitch, RadioRow, Table, Tabs, Td, Tr } from './table';

export {
  bpsToPct,
  capacityBody,
  pctToBps,
  policyBody,
  policyTexts,
  RULE_FIELDS,
  ruleBody,
  ruleTexts,
} from './pricing-more';

type Tab = 'prices' | 'groups' | 'capacity' | 'cancel' | 'areas';
const TABS: { key: Tab; label: MessageKey }[] = [
  { key: 'prices', label: 'cPricing' },
  { key: 'groups', label: 'cgTabGroups' },
  { key: 'capacity', label: 'cSlotCapacity' },
  { key: 'cancel', label: 'cTabCancelPolicy' },
  { key: 'areas', label: 'saTab' },
];

export type AdminService = Service & { active?: boolean; sort_order?: number };

export default function PricingScreen() {
  const { t } = useT();
  const { role } = useSession();
  const [tab, setTab] = useState<Tab>('prices');
  const [advanced, setAdvanced] = useState(false);
  const [creating, setCreating] = useState(false);
  const creatingHeld = useHeld(creating || null);
  return (
    <Screen max={1100}>
      <View style={s.top}>
        <View style={s.grow}>
          {advanced ? null : (
            <Tabs tabs={TABS.map((x) => ({ key: x.key, label: t(x.label) }))} value={tab} onChange={setTab} />
          )}
        </View>
        <SecondaryButton
          label={`${t('cCatalogAdvanced')} ${advanced ? '▴' : '▾'}`}
          onPress={() => setAdvanced(!advanced)}
        />
        {!advanced && tab === 'prices' && isAdmin(role) ? (
          <PrimaryButton compact label={t('cgNewService')} onPress={() => setCreating(true)} />
        ) : null}
      </View>
      {advanced ? (
        <Advanced />
      ) : tab === 'prices' ? (
        <PricesTab onFormula={() => setAdvanced(true)} />
      ) : tab === 'groups' ? (
        <GroupsTab />
      ) : tab === 'capacity' ? (
        <CapacityTab />
      ) : tab === 'areas' ? (
        <AreasTab />
      ) : (
        <CancelTab />
      )}
      {creatingHeld ? <NewServiceDialog visible={creating} onClose={() => setCreating(false)} /> : null}
    </Screen>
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

/** 새 상품's pricing choice (k08f): 고정 가격, 개수 선택 (옵션별 가격) or 질문으로 계산. */
export type NewPricing = 'fixed' | 'counts' | 'quote';

export interface NewServiceForm {
  /** Optional: the dialog makes one from the clock when the owner does not give one. */
  code?: string;
  name: string;
  /** Default 고정 가격. */
  pricing?: NewPricing;
  price: string;
  minutes: string;
  /** 개수 선택 rows: name, price, minutes. */
  options?: { name: string; price: string; minutes: string }[];
  needsPreparation?: boolean;
  /** Kept for callers of the older two-way form. */
  quote?: boolean;
  /** A bundled picture key or an uploaded picture's link; '' or none keeps the default art. */
  icon?: string;
}

/** A service code nobody typed: `svc_` and the time in base 36, so two new products never share one. */
export const newServiceCode = (now: number = Date.now()) => `svc_${now.toString(36)}`;

/**
 * POST body for a new product. Made switched off (k08f: shown to customers only once the owner turns 판매 on), at the
 * end of the list. Null when the name, code or a number is not valid.
 */
export function newServiceBody(f: NewServiceForm): Json | null {
  const code = (f.code ?? '').trim() || newServiceCode();
  const name = f.name.trim();
  if (!SERVICE_CODE.test(code) || name === '') return null;
  const kind: NewPricing = f.quote ? 'quote' : (f.pricing ?? 'fixed');
  let pricing: Pricing | null;
  if (kind === 'quote') pricing = { type: 'quote' };
  else if (kind === 'fixed') pricing = pricingFrom({ type: 'fixed' }, { price: f.price, minutes: f.minutes });
  else {
    const rows = (f.options ?? []).filter((o) => o.name.trim() !== '');
    const units = rows.map((o) => ({ label_key: o.name.trim(), price: toInt(o.price), minutes: toInt(o.minutes) }));
    const bad =
      units.length === 0 || units.some((u) => u.price === null || u.minutes === null || u.price < 0 || u.minutes < 0);
    pricing = bad ? null : ({ type: 'counts', units, multi_discount_bps: 0 } as Pricing);
  }
  if (!pricing) return null;
  return {
    code,
    pricing,
    needs_preparation: f.needsPreparation ?? false,
    max_pyeong: null,
    content: f.icon ? { name, icon: f.icon } : { name },
    active: false,
    sort_order: 1000,
  };
}

const TYPE_LABEL: Record<string, MessageKey> = {
  fixed: 'v9TypeFixed',
  unit: 'v9TypeCounts',
  counts: 'v9TypeCounts',
  quote: 'v9TypeQuote',
};

/** 가격 방식 of a row. */
export const pricingType = (t: T, p: Pricing) => t(TYPE_LABEL[p.type] ?? 'v9TypeFixed');

/** 소요 시간: "2시간", "1~3시간", or "—" when the service has no time (question-priced, or 0 minutes). */
export function durationText(t: T, p: Pricing): string {
  const mins = p.type === 'fixed' ? [p.minutes ?? 0] : (p.units ?? []).map((u) => u.minutes);
  const hours = mins.filter((m) => m > 0).map((m) => Math.round((m / 60) * 10) / 10);
  if (p.type === 'quote' || hours.length === 0) return '—';
  const lo = Math.min(...hours);
  const hi = Math.max(...hours);
  return lo === hi ? t('v9Hours', { h: lo }) : t('v9HoursRange', { a: lo, b: hi });
}

/**
 * 예상 가격 as the design writes it: one price; "개당 59,000원" for one option; every option for counts services
 * ("벽걸이 79,000 · 스탠드 119,000원"); first ~ last for a pick-one list ("1개 39,000원 ~ 4개 84,000원").
 */
export function estimateText(t: T, won: (n: number) => string, unit: (k: string) => string, p: Pricing): string {
  const units = p.units ?? [];
  if (p.type === 'quote') return t('v9QuoteSummary');
  if (p.type === 'fixed') return won(p.price ?? 0);
  if (units.length === 1) return t('v9PerUnit', { price: won(units[0]!.price) });
  if (p.type === 'counts') return units.map((u) => `${unit(u.label_key)} ${won(u.price)}`).join(' · ');
  const first = units[0];
  const last = units[units.length - 1];
  return first && last
    ? `${unit(first.label_key)} ${won(first.price)} ~ ${unit(last.label_key)} ${won(last.price)}`
    : '';
}

const iconOf = (sv: AdminService) =>
  typeof sv.content?.icon === 'string' && sv.content.icon !== '' ? sv.content.icon : `svc_${sv.code}`;

function PricesTab({ onFormula }: { onFormula: () => void }) {
  const { t, won, service, unit, lang } = useT();
  const { role } = useSession();
  const api = useApi();
  const { run } = useRun();
  const services = useAdmin(['services'], (a) => adminServices(a) as Promise<AdminService[]>);
  const [editing, setEditing] = useState<AdminService | null>(null);
  const editingHeld = useHeld(editing);
  const admin = isAdmin(role);
  const nameOf = (sv: AdminService) => localized(sv.content?.name, lang) || service(sv.code);
  const setActive = (sv: AdminService, on: boolean) =>
    void run(() => updateService(api, sv.code, serviceBody(sv, sv.pricing, on)), { done: 'cSaved' });
  return (
    <>
      <Loaded query={services}>
        {(rows) => (
          <Table>
            <Tr head>
              <Td head flex={2}>
                {t('v9ColService')}
              </Td>
              <Td head>{t('v9ColPriceType')}</Td>
              <Td head flex={3}>
                {t('v9ColEstimate')}
              </Td>
              <Td head>{t('v9ColDuration')}</Td>
              <Td head width={48} end>
                {t('v9ColSale')}
              </Td>
            </Tr>
            {rows.map((sv) => (
              <Tr key={sv.code} label={nameOf(sv)} onPress={() => setEditing(sv)}>
                <Td flex={2}>
                  <View style={s.svc}>
                    <Icon id={iconOf(sv)} size={28} />
                    <Txt style={s.cell}>{nameOf(sv)}</Txt>
                  </View>
                </Td>
                <Td muted>{pricingType(t, sv.pricing)}</Td>
                <Td flex={3} strong={sv.pricing.type === 'fixed'} muted={sv.pricing.type === 'quote'}>
                  {estimateText(t, won, unit, sv.pricing)}
                </Td>
                <Td>{durationText(t, sv.pricing)}</Td>
                <Td width={48} end>
                  <CellSwitch
                    label={`${nameOf(sv)} ${t('v9ColSale')}`}
                    value={sv.active !== false}
                    onChange={(on) => (admin ? setActive(sv, on) : undefined)}
                  />
                </Td>
              </Tr>
            ))}
          </Table>
        )}
      </Loaded>
      {editingHeld ? (
        <ServiceDialog
          key={editingHeld.code}
          visible={editing !== null}
          sv={editingHeld}
          name={nameOf(editingHeld)}
          onClose={() => setEditing(null)}
          onFormula={() => {
            setEditing(null);
            onFormula();
          }}
        />
      ) : null}
    </>
  );
}

/** The seven questions customers answer for 입주 · 이사 · 집 전체 (k08g, same as the customer app). */
const QUOTE_QUESTIONS: MessageKey[] = ['v9Q1', 'v9Q2', 'v9Q3', 'v9Q4', 'v9Q5', 'v9Q6', 'v9Q7'];

function ServiceDialog({
  visible,
  sv,
  name,
  onClose,
  onFormula,
}: {
  visible: boolean;
  sv: AdminService;
  name: string;
  onClose: () => void;
  onFormula: () => void;
}) {
  const { t, unit } = useT();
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
  const save = async () => {
    const pricing = pricingFrom(sv.pricing, texts);
    if (!pricing) return toast(t('cgServiceInvalid'));
    const ok = await run(() => updateService(api, sv.code, serviceBody(sv, pricing, active, icon, card)), {
      done: 'cSaved',
    });
    if (ok !== undefined) onClose();
  };
  const p = sv.pricing;
  const option = (label: string, pk: string, mk: string) => (
    <View key={pk} style={s.optRow}>
      <Txt style={s.grow}>{label}</Txt>
      <Field
        accessibilityLabel={`${label} ${t('v9PriceWon')}`}
        value={texts[pk] ?? ''}
        onChangeText={(v) => setTexts({ ...texts, [pk]: v })}
        keyboardType="number-pad"
        style={s.priceField}
      />
      <Field
        accessibilityLabel={`${label} ${t('v9Minutes')}`}
        value={texts[mk] ?? ''}
        onChangeText={(v) => setTexts({ ...texts, [mk]: v })}
        keyboardType="number-pad"
        style={s.minField}
      />
    </View>
  );
  return (
    <GlassDialog
      visible={visible}
      title={name}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      onConfirm={() => void save()}
      onCancel={onClose}
      busy={busy}
    >
      <DialogScroll>
        <Muted>{pricingType(t, p)}</Muted>
        <View style={s.ruled}>
          <ToggleRow label={t('cActive')} hint={t('cgArchiveHint')} value={active} onChange={setActive} />
        </View>
        {p.type === 'quote' ? (
          <>
            <Txt variant="label" color={light.inkSoft}>
              {t('v9Questions7')}
            </Txt>
            {QUOTE_QUESTIONS.map((q, i) => (
              <View key={q} style={s.qRow}>
                <Txt style={s.qNum}>{String(i + 1)}</Txt>
                <Txt style={s.grow}>{t(q)}</Txt>
              </View>
            ))}
            <Muted>{t('v9QuoteNote')}</Muted>
            <View style={s.start}>
              <TextButton label={t('v9OpenFormula')} onPress={onFormula} />
            </View>
          </>
        ) : (
          <>
            <View style={s.optRow}>
              <Txt variant="label" color={light.inkSoft} style={s.grow}>
                {t('v9Option')}
              </Txt>
              <Txt variant="label" color={light.inkSoft} style={s.priceField}>
                {t('v9PriceWon')}
              </Txt>
              <Txt variant="label" color={light.inkSoft} style={s.minField}>
                {t('v9Minutes')}
              </Txt>
            </View>
            {p.type === 'fixed'
              ? option(t('v9OptBase'), 'price', 'minutes')
              : (p.units ?? []).map((u, i) => option(unit(u.label_key), `p${i}`, `m${i}`))}
            <Muted>{t('v9EstimateNote')}</Muted>
          </>
        )}
        {/* Not drawn in k08: the website price card's texts and the service picture (kept from the console). */}
        <Muted>{t('cgSvcTextsHint')}</Muted>
        {cardField('name_ko', t('cgSvcNameKo'))}
        {cardField('name_en', t('cgSvcNameEn'))}
        {cardField('desc_ko', t('cgSvcDescKo'))}
        {cardField('desc_en', t('cgSvcDescEn'))}
        <IconPicker value={icon} fallback={`svc_${sv.code}`} name={name} onChange={setIcon} />
      </DialogScroll>
    </GlassDialog>
  );
}

const EMPTY_OPTION = { name: '', price: '', minutes: '' };

function NewServiceDialog({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const groups = useAdmin(['service-groups'], adminServiceGroups);
  const [f, setF] = useState<NewServiceForm & { group: string | null }>({
    name: '',
    pricing: 'fixed',
    price: '',
    minutes: '',
    options: [EMPTY_OPTION],
    needsPreparation: false,
    icon: '',
    group: null,
  });
  const setOption = (i: number, patch: Partial<typeof EMPTY_OPTION>) =>
    setF({ ...f, options: (f.options ?? []).map((o, j) => (j === i ? { ...o, ...patch } : o)) });
  const save = async () => {
    const body = newServiceBody(f);
    if (!body) return toast(t('cgServiceInvalid'));
    const ok = await run(() => createService(api, body), {
      done: 'cgServiceCreated',
      failure: (e) => (isApiError(e, 'service_exists') ? t('cgCodeTaken') : null),
    });
    if (ok === undefined) return;
    const group = (groups.data ?? []).find((g) => g.code === f.group);
    // 홈 묶음: the new product joins the end of the chosen group.
    if (group) await run(() => updateServiceGroup(api, group.code, joinGroup(group, String(body.code))));
    onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('cgNewService')}
      confirmLabel={t('v9Create')}
      cancelLabel={t('cancel')}
      onConfirm={() => void save()}
      onCancel={onClose}
      busy={busy}
    >
      <DialogScroll>
        <LabeledField label={t('v9ServiceName')} value={f.name} onChangeText={(name) => setF({ ...f, name })} />
        <Txt variant="label" color={light.inkSoft}>
          {t('v9HomeGroup')}
        </Txt>
        <FilterChips
          inset={0}
          wrap
          options={(groups.data ?? []).map((g) => ({ key: g.code, label: g.title?.ko ?? g.code }))}
          value={f.group ?? ''}
          onChange={(group) => setF({ ...f, group: group === f.group ? null : group })}
        />
        <Txt variant="label" color={light.inkSoft}>
          {t('v9ColPriceType')}
        </Txt>
        <View>
          {(['fixed', 'counts', 'quote'] as const).map((k) => (
            <RadioRow
              key={k}
              label={t(k === 'fixed' ? 'v9RadioFixed' : k === 'counts' ? 'v9RadioCounts' : 'v9RadioQuote')}
              on={f.pricing === k}
              onPress={() => setF({ ...f, pricing: k })}
            />
          ))}
        </View>
        {f.pricing === 'fixed' ? (
          <View style={s.pair}>
            <View style={s.grow}>
              <LabeledField
                label={t('v9PriceWon')}
                value={f.price}
                onChangeText={(price) => setF({ ...f, price })}
                keyboardType="number-pad"
              />
            </View>
            <View style={s.grow}>
              <LabeledField
                label={t('v9Minutes')}
                value={f.minutes}
                onChangeText={(minutes) => setF({ ...f, minutes })}
                keyboardType="number-pad"
              />
            </View>
          </View>
        ) : null}
        {f.pricing === 'counts' ? (
          <>
            {(f.options ?? []).map((o, i) => (
              <View key={i} style={s.optRow}>
                <Field
                  accessibilityLabel={`${t('v9Option')} ${i + 1}`}
                  placeholder={t('v9Option')}
                  value={o.name}
                  onChangeText={(name) => setOption(i, { name })}
                  style={s.grow}
                />
                <Field
                  accessibilityLabel={`${t('v9Option')} ${i + 1} ${t('v9PriceWon')}`}
                  placeholder={t('v9PriceWon')}
                  value={o.price}
                  onChangeText={(price) => setOption(i, { price })}
                  keyboardType="number-pad"
                  style={s.priceField}
                />
                <Field
                  accessibilityLabel={`${t('v9Option')} ${i + 1} ${t('v9Minutes')}`}
                  placeholder={t('v9Minutes')}
                  value={o.minutes}
                  onChangeText={(minutes) => setOption(i, { minutes })}
                  keyboardType="number-pad"
                  style={s.minField}
                />
              </View>
            ))}
            <View style={s.start}>
              <TextButton
                label={t('v9AddOption')}
                onPress={() => setF({ ...f, options: [...(f.options ?? []), EMPTY_OPTION] })}
              />
            </View>
          </>
        ) : null}
        <ToggleRow
          label={t('v9NeedsPrep')}
          hint={t('v9NeedsPrepHint')}
          value={f.needsPreparation === true}
          onChange={(needsPreparation) => setF({ ...f, needsPreparation })}
        />
        <IconPicker
          value={f.icon ?? ''}
          fallback="svc_whole_home"
          name={f.name || t('cgNewServiceTitle')}
          onChange={(icon) => setF({ ...f, icon })}
        />
      </DialogScroll>
    </GlassDialog>
  );
}

/** The group's PUT body with `code` added at the end of its services. */
export const joinGroup = (g: ServiceGroup, code: string): Json => {
  const d = groupDraft(g);
  return groupBody({ ...d, members: d.members.includes(code) ? d.members : [...d.members, code] });
};

const s = StyleSheet.create({
  grow: { flex: 1, minWidth: 0 },
  top: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  start: { alignSelf: 'flex-start' },
  svc: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  cell: { fontSize: 14, lineHeight: 20, flexShrink: 1 },
  ruled: { borderTopWidth: 1, borderBottomWidth: 1, borderColor: light.line, paddingVertical: space.sm },
  optRow: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  priceField: { width: 150 },
  minField: { width: 90 },
  pair: { flexDirection: 'row', gap: space.lg },
  qRow: { flexDirection: 'row', gap: space.sm },
  qNum: { width: 28 },
});

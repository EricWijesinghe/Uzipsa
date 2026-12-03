// 서비스 가격 tabs past the price table (design v1.9): 시간대별 수용량 (k08c), 취소 정책 (k08d) and 고급 설정 (k08e:
// 견적 산정식, 피크 요금, 품질 기준, one 저장 for all three). 예약금 비율 is not shown: V1 is paid in full.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  clearSampleData,
  getAutoRefund,
  getCancelPolicy,
  getPricingRule,
  getSettings,
  getSlotCapacity,
  putCancelPolicy,
  putPricingRule,
  putSettings,
  putAutoRefund,
  putSlotCapacity,
  sampleDataCount,
  useApi,
  type Json,
  type PricingRule,
} from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { Field, PrimaryButton, SecondaryButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { Loaded, Muted, str, toInt, useAdmin, useRun } from '../kit';
import { CellSwitch, SettingRow, Table, Td, Tr } from './table';

// ---- 시간대별 수용량 ----

/** `[[hour, cap|null]]` from the typed fields; an empty field means no limit. */
export const capacityBody = (texts: Record<number, string>): [number, number | null][] =>
  Object.entries(texts).map(([h, v]) => [Number(h), toInt(v)]);

/** The three columns of k08c: the visit hours 7~20 split into morning, afternoon and evening start hours. */
export const BANDS: { label: MessageKey; hours: number[] }[] = [
  { label: 'v9Band1', hours: [7, 8, 9, 10, 11] },
  { label: 'v9Band2', hours: [12, 13, 14, 15] },
  { label: 'v9Band3', hours: [16, 17, 18, 19, 20] },
];

/** A band's shown value: its first hour's limit ('' = no limit). */
export function bandText(rows: [number, number | null][], hours: number[]): string {
  const found = rows.find(([h]) => hours.includes(h));
  return found ? str(found[1]) : '';
}

/** PUT body for the bands the owner changed: every start hour of each gets the band's number. */
export function bandBody(texts: Record<number, string>, touched: readonly number[]): [number, number | null][] {
  return touched.flatMap((i) =>
    (BANDS[i]?.hours ?? []).map((h) => [h, toInt(texts[i] ?? '')] as [number, number | null]),
  );
}

export function CapacityTab() {
  const caps = useAdmin(['slot-capacity'], getSlotCapacity);
  return <Loaded query={caps}>{(rows) => <CapacityForm rows={rows} />}</Loaded>;
}

function CapacityForm({ rows }: { rows: [number, number | null][] }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [texts, setTexts] = useState<Record<number, string>>(() =>
    Object.fromEntries(BANDS.map((b, i) => [i, bandText(rows, b.hours)])),
  );
  const [touched, setTouched] = useState<number[]>([]);
  return (
    <View style={s.narrow}>
      <Muted>{t('cSlotCapacityHint')}</Muted>
      <Table>
        <Tr head>
          <Td head width={120}>
            {t('v9ColDays')}
          </Td>
          {BANDS.map((b) => (
            <Td head key={b.label}>
              {t(b.label)}
            </Td>
          ))}
        </Tr>
        {/* shortcut: one row for every day; 평일 · 토요일 · 일요일 rows need a day column in slot_capacity on the server. */}
        <Tr>
          <Td width={120}>{t('v9AllDays')}</Td>
          {BANDS.map((b, i) => (
            <Td key={b.label}>
              <Field
                accessibilityLabel={t(b.label)}
                placeholder={t('cUnlimited')}
                value={texts[i] ?? ''}
                onChangeText={(v) => {
                  setTexts({ ...texts, [i]: v });
                  if (!touched.includes(i)) setTouched([...touched, i]);
                }}
                keyboardType="number-pad"
                style={s.small}
              />
            </Td>
          ))}
        </Tr>
      </Table>
      <View style={s.start}>
        <PrimaryButton
          compact
          label={t('save')}
          busy={busy}
          onPress={() => void run(() => putSlotCapacity(api, bandBody(texts, touched)), { done: 'cSaved' })}
        />
      </View>
    </View>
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

/** The percent of the tier that starts `days` before the visit ('' when there is none). */
export const tierPercent = (p: PolicyTexts, days: number) => p.tiers.find((x) => toInt(x.days) === days)?.percent ?? '';

/** The policy with the `days` tier set to `percent` (added when missing), tiers kept furthest first. */
export function withTier(p: PolicyTexts, days: number, percent: string): PolicyTexts {
  const rest = p.tiers.filter((x) => toInt(x.days) !== days);
  const tiers = [...rest, { days: String(days), percent }].sort((a, b) => (toInt(b.days) ?? 0) - (toInt(a.days) ?? 0));
  return { ...p, tiers };
}

/** The 결제 기한 setting (운영 규칙 › 영업): hours a payment request stays payable. */
const DEADLINE_KEY = 'payment_request_hours';

export function CancelTab() {
  const policy = useAdmin(['cancel-policy'], getCancelPolicy);
  const business = useAdmin(['settings', 'business'], (api) => getSettings(api, 'business'));
  // 정책대로 자동 환불 joins the form once read; the rest of the tab does not wait on it.
  const auto = useAdmin(['auto-refund'], getAutoRefund).data?.on ?? null;
  return (
    <Loaded query={policy}>
      {(data) => {
        const items = (business.data?.items ?? []) as { key: string; value: unknown }[];
        const hours = items.find((i) => i.key === DEADLINE_KEY)?.value;
        return <PolicyForm key={`${str(hours)}-${auto}`} data={data} hours={str(hours ?? 48)} autoRefund={auto} />;
      }}
    </Loaded>
  );
}

function PolicyForm({
  data,
  hours: savedHours,
  autoRefund,
}: {
  data: Json;
  hours: string;
  autoRefund: boolean | null;
}) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [p, setP] = useState(() => policyTexts(data));
  const [hours, setHours] = useState(savedHours);
  const [auto, setAuto] = useState(autoRefund);
  const free = tierPercent(p, 2) || '0';
  const save = async () => {
    const ok = await run(() => putCancelPolicy(api, policyBody(p)), { done: 'cSaved' });
    if (ok === undefined) return;
    if (auto !== null && auto !== autoRefund && (await run(() => putAutoRefund(api, auto))) === undefined) return;
    if (hours === savedHours) return;
    const n = toInt(hours);
    if (n === null) return toast(t('cInvalidValue'));
    await run(() => putSettings(api, 'business', { values: { [DEADLINE_KEY]: n } }));
  };
  const feeCell = (days: number, label: string) => (
    <View style={s.pct}>
      <Field
        accessibilityLabel={label}
        value={tierPercent(p, days)}
        onChangeText={(v) => setP(withTier(p, days, v))}
        keyboardType="number-pad"
        style={s.small}
      />
      <Txt>%</Txt>
    </View>
  );
  return (
    <View style={s.narrow}>
      {data.is_default ? <Txt color={light.brand}>{t('cPolicyDefaultBanner')}</Txt> : null}
      <Table>
        <Tr head>
          <Td head flex={2}>
            {t('v9ColCancelWhen')}
          </Td>
          <Td head flex={2}>
            {t('v9ColFee')}
          </Td>
          <Td head flex={2}>
            {t('v9ColRefund')}
          </Td>
        </Tr>
        <Tr>
          <Td flex={2}>{t('v9Tier2')}</Td>
          <Td flex={2} strong>{`${free}%`}</Td>
          <Td flex={2}>{t('v9RefundFull')}</Td>
        </Tr>
        <Tr>
          <Td flex={2}>{t('v9Tier1')}</Td>
          <Td flex={2}>{feeCell(1, t('v9Tier1'))}</Td>
          <Td flex={2} muted>
            {t('v9RefundRest')}
          </Td>
        </Tr>
        <Tr>
          <Td flex={2}>{t('v9Tier0')}</Td>
          <Td flex={2}>{feeCell(0, t('v9Tier0'))}</Td>
          <Td flex={2} muted>
            {t('v9RefundRest')}
          </Td>
        </Tr>
      </Table>
      {auto === null ? null : (
        <SettingRow title={t('v9AutoRefund')} hint={t('v9AutoRefundHint')}>
          <CellSwitch label={t('v9AutoRefund')} value={auto} onChange={setAuto} />
        </SettingRow>
      )}
      <SettingRow title={t('v9PayDeadline')} hint={t('v9PayDeadlineHint')}>
        <View style={s.pct}>
          <Field
            accessibilityLabel={t('v9PayDeadline')}
            value={hours}
            onChangeText={setHours}
            keyboardType="number-pad"
            style={s.small}
          />
          <Txt>{t('v9HoursUnit')}</Txt>
        </View>
      </SettingRow>
      <View style={s.start}>
        <PrimaryButton compact label={t('save')} busy={busy} onPress={() => void save()} />
      </View>
    </View>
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

/** 견적 산정식 as drawn (k08e): base price by size on the left, additions on the right. */
const FORMULA_LEFT: { key: string; label: MessageKey }[] = [
  { key: 'base_studio', label: 'v9F_studio' },
  { key: 'base_one_and_half', label: 'v9F_oneHalf' },
  { key: 'base_two_rooms', label: 'v9F_two' },
  { key: 'base_three_rooms', label: 'v9F_three' },
  { key: 'base_four_plus', label: 'v9F_fourPlus' },
];
const FORMULA_RIGHT: { key: string; label: MessageKey }[] = [
  { key: 'duplex', label: 'v9F_duplex' },
  { key: 'per_extra_bathroom', label: 'v9F_bathroom' },
  { key: 'per_balcony', label: 'v9F_balcony' },
  { key: 'no_elevator_high_floor', label: 'v9F_noElevator' },
];

/** 인테리어 후 is a surcharge in basis points under type_bps. */
const INTERIOR = 'after_interior';

/** The formula PUT body: the drawn won amounts and the 인테리어 후 percent over the loaded formula. */
export function formulaBody(data: Json, texts: Record<string, string>): Json | null {
  const out: Json = { ...data };
  for (const { key } of [...FORMULA_LEFT, ...FORMULA_RIGHT]) {
    const n = toInt(texts[key] ?? '');
    if (n === null || n < 0) return null;
    out[key] = n;
  }
  const bps = pctToBps(texts[INTERIOR] ?? '');
  if (bps === null) return null;
  out.type_bps = { ...((data.type_bps as Json | undefined) ?? {}), [INTERIOR]: bps };
  return out;
}

/** 피크 요금 (주말·연휴): the weekend and holiday surcharge, both set from the one field; off = 0. */
export function peakBody(data: Json, pct: string, on: boolean): Json | null {
  const bps = on ? pctToBps(pct) : 0;
  if (bps === null) return null;
  return { ...data, weekend_bps: bps, public_holiday_bps: bps, apply_to_fixed: data.apply_to_fixed === true };
}

export function Advanced() {
  const formula = useAdmin(['rule', 'quote-formula'], (api) => getPricingRule(api, 'quote-formula'));
  const peak = useAdmin(['rule', 'peak-pricing'], (api) => getPricingRule(api, 'peak-pricing'));
  const quality = useAdmin(['rule', 'quality-thresholds'], (api) => getPricingRule(api, 'quality-thresholds'));
  return (
    <Loaded query={formula}>
      {(f) => (
        <Loaded query={peak}>
          {(p) => <Loaded query={quality}>{(q) => <AdvancedForm formula={f} peak={p} quality={q} />}</Loaded>}
        </Loaded>
      )}
    </Loaded>
  );
}

function AdvancedForm({ formula, peak, quality }: { formula: Json; peak: Json; quality: Json }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [f, setF] = useState<Record<string, string>>(() => ({
    ...Object.fromEntries([...FORMULA_LEFT, ...FORMULA_RIGHT].map(({ key }) => [key, str(formula[key])])),
    [INTERIOR]: bpsToPct(Number((formula.type_bps as Json | undefined)?.[INTERIOR] ?? 0)),
  }));
  const peakBps = Number(peak.weekend_bps ?? 0);
  const [peakPct, setPeakPct] = useState(bpsToPct(peakBps));
  const [peakOn, setPeakOn] = useState(peakBps > 0 || Number(peak.public_holiday_bps ?? 0) > 0);
  const [peakTouched, setPeakTouched] = useState(false);
  const [warning, setWarning] = useState(str(quality.warning_below));
  const cell = (key: string, label: string, prefix = '') => (
    <View style={s.pct}>
      {prefix ? <Txt>{prefix}</Txt> : null}
      <Field
        accessibilityLabel={label}
        value={f[key] ?? ''}
        onChangeText={(v) => setF({ ...f, [key]: v })}
        keyboardType="number-pad"
        style={s.money}
      />
      <Txt>{key === INTERIOR ? '%' : t('v9Won')}</Txt>
    </View>
  );
  const save = async () => {
    const fb = formulaBody(formula, f);
    const pb = peakTouched ? peakBody(peak, peakPct, peakOn) : peak;
    const w = toInt(warning);
    if (!fb || !pb || w === null) return toast(t('cgCodeInvalid'));
    const ok = await run(() => putPricingRule(api, 'quote-formula', fb));
    if (ok === undefined) return;
    if (peakTouched) {
      const okPeak = await run(() => putPricingRule(api, 'peak-pricing', pb));
      if (okPeak === undefined) return;
    }
    await run(() => putPricingRule(api, 'quality-thresholds', { ...quality, warning_below: w }), { done: 'cSaved' });
  };
  return (
    <View style={s.advanced}>
      <View style={s.section}>
        <View style={s.titleRow}>
          <Txt variant="titleSmall" weight="700">
            {t('cFormula')}
          </Txt>
          <Txt variant="small" color={light.inkMuted}>
            {t('v9FormulaFor')}
          </Txt>
        </View>
        <Table>
          <Tr head>
            <Td head flex={2}>
              {t('v9ColAnswer')}
            </Td>
            <Td head>{t('v9ColAmount')}</Td>
            <Td head flex={2}>
              {t('v9ColAnswer')}
            </Td>
            <Td head>{t('v9ColAmount')}</Td>
          </Tr>
          {FORMULA_LEFT.map((l, i) => {
            const r = FORMULA_RIGHT[i];
            return (
              <Tr key={l.key}>
                <Td flex={2}>{t(l.label)}</Td>
                <Td>{cell(l.key, t(l.label))}</Td>
                <Td flex={2}>{t(r ? r.label : 'v9F_interior')}</Td>
                <Td>{r ? cell(r.key, t(r.label), '+') : cell(INTERIOR, t('v9F_interior'), '+')}</Td>
              </Tr>
            );
          })}
        </Table>
      </View>
      <SettingRow title={t('cgTabPeak')} hint={t('v9PeakHint')}>
        <View style={s.pct}>
          <Txt>+</Txt>
          <Field
            accessibilityLabel={t('cgTabPeak')}
            value={peakPct}
            onChangeText={(v) => {
              setPeakPct(v);
              setPeakTouched(true);
            }}
            keyboardType="decimal-pad"
            style={s.small}
          />
          <Txt>%</Txt>
          <CellSwitch
            label={`${t('cgTabPeak')} · ${t('v9PeakHint')}`}
            value={peakOn}
            onChange={(on) => {
              setPeakOn(on);
              setPeakTouched(true);
            }}
          />
        </View>
      </SettingRow>
      <SettingRow title={t('cgTabQuality')} hint={t('v9QualityHint')}>
        <Field
          accessibilityLabel={t('cgTabQuality')}
          value={warning}
          onChangeText={setWarning}
          keyboardType="number-pad"
          style={s.small}
        />
      </SettingRow>
      <SampleDataRow />
      <View style={s.start}>
        <PrimaryButton compact label={t('save')} busy={busy} onPress={() => void save()} />
      </View>
    </View>
  );
}

/** 샘플 데이터 (k08e): how many sample bookings and customers there are, and 샘플 데이터 지우기 behind the k09b confirm. */
function SampleDataRow() {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const count = useAdmin(['sample-data'], sampleDataCount);
  const [confirm, setConfirm] = useState(false);
  const n = count.data?.count ?? 0;
  if (n === 0) return null;
  const clear = async () => {
    const ok = await run(() => clearSampleData(api), { done: 'v9SampleDataCleared' });
    if (ok !== undefined) setConfirm(false);
  };
  return (
    <>
      <SettingRow title={t('v9SampleData')} hint={t('v9SampleDataHint', { n })}>
        <SecondaryButton label={t('v9SampleDataClear')} onPress={() => setConfirm(true)} disabled={busy} />
      </SettingRow>
      <GlassDialog
        visible={confirm}
        title={t('v9SampleDataConfirm')}
        body={t('v9SampleDataConfirmBody')}
        confirmLabel={t('delete')}
        danger
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setConfirm(false)}
        onConfirm={() => void clear()}
      />
    </>
  );
}

const s = StyleSheet.create({
  narrow: { maxWidth: 900, gap: space.md },
  advanced: { maxWidth: 980 },
  section: { gap: 10, paddingBottom: space.xl, borderBottomWidth: 1, borderBottomColor: light.line },
  titleRow: { flexDirection: 'row', alignItems: 'baseline', gap: space.sm },
  start: { alignSelf: 'flex-start', paddingTop: space.lg },
  pct: { flexDirection: 'row', alignItems: 'center', gap: space.xs },
  small: { minHeight: 36, width: 90 },
  money: { minHeight: 36, width: 110 },
});

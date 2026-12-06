// 재무 (M5.2b, port of the Flutter finance screen; admins only): 보고서 has the period KPIs, the trend, the payment mix,
// the partner and service tables and the accountant CSVs; 세무 has the VAT, withholding and tax-invoice exports and the
// tax-invoice queue; 지급 계좌 is the payee approval list (M2.4). Every figure is integer won from the server.

import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  financeExpiredRequests,
  financeExport,
  financePartners,
  financeSeries,
  financeServices,
  financeSummary,
  useApi,
  type Json,
  type Query,
} from '@uzipsa/api';
import { isYmd } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { DataRow, FilterChips, SecondaryButton, Txt, light, radii, space, statusHues } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Reveal, Screen, s as kit, str, useAdmin } from '../kit';
import { TaxMonths, TaxSection, useExport, usePeriodQuery } from './finance-tax';
import { Tabs } from './table';
import PayoutAccountsScreen from './payout-accounts';

export type Period = 'day' | 'week' | 'month' | 'custom';
export type Grain = 'day30' | 'day90' | 'week' | 'month';
type Tab = 'report' | 'tax' | 'payee';

/**
 * The period as the server reads it, or null while a custom range is not two real dates in order: nothing loads or
 * exports then (a silent fallback to the month would export, and mark, the wrong rows).
 */
export function periodQuery(period: Period, from: string, to: string): Query | null {
  if (period !== 'custom') return { period };
  return isYmd(from) && isYmd(to) && from <= to ? { period, from, to } : null;
}

/** Report reads stay out of `['admin']`: realtime events and actions refetch that prefix, and these are aggregates. */
const REPORT_KEY = 'finance';

export const GRAIN_QUERY: Record<Grain, Query> = {
  day30: { grain: 'day', days: 30 },
  day90: { grain: 'day', days: 90 },
  week: { grain: 'week' },
  month: { grain: 'month' },
};

/** Integer field of a server row; anything else reads as 0. */
export const n = (row: unknown, key: string): number => {
  const v = (row as Json | null | undefined)?.[key];
  return typeof v === 'number' && Number.isFinite(v) ? v : 0;
};
export const payout = (row: unknown, key: string) => n((row as Json | null | undefined)?.payouts, key);
const rows = (v: unknown): Json[] => (Array.isArray(v) ? (v as Json[]) : []);

/** Amount paid in the period as one payment kind (`payment_kinds`: full, deposit or balance); 0 when none. */
export const kindAmount = (summary: Json, kind: string) =>
  rows(summary.payment_kinds)
    .filter((r) => r.kind === kind)
    .reduce((sum, r) => sum + n(r, 'amount'), 0);

/** Checkout methods the design groups as 간편결제 (x03). */
const EASY_PAY = new Set(['kakaopay', 'naverpay', 'tosspay', 'payco', 'samsungpay', 'applepay']);

/** Paid amount and count per drawn group: 카드, 간편결제, 가상계좌, and the rest (계좌이체, 휴대폰). */
export function methodGroups(methods: Json[]) {
  const out = { card: 0, easy: 0, virtual: 0, other: 0, count: 0 };
  for (const m of methods) {
    const code = str(m.method);
    const key =
      code === 'card' ? 'card' : EASY_PAY.has(code) ? 'easy' : code === 'virtual_account' ? 'virtual' : 'other';
    out[key] += n(m, 'amount');
    out.count += n(m, 'count');
  }
  return out;
}

/** Basis points as a percent with one decimal: 1234 -> "12.3%". */
export const bpsPercent = (bps: number) => `${(bps / 100).toFixed(1)}%`;

/** Whole percent of `total`, or '' when there is no total. */
export const share = (amount: number, total: number) => (total > 0 ? ` (${Math.round((amount * 100) / total)}%)` : '');

export default function FinanceScreen() {
  const { t } = useT();
  const [tab, setTab] = useState<Tab>('report');
  const [period, setPeriod] = useState<Period>('month');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const query = periodQuery(period, from, to);
  const periods: { key: Period; label: MessageKey }[] = [
    { key: 'day', label: 'fPeriodDay' },
    { key: 'week', label: 'fPeriodWeek' },
    { key: 'month', label: 'fPeriodMonth' },
    { key: 'custom', label: 'fPeriodCustom' },
  ];
  // The period carries from the report to the tax tools, as one page did in the previous console.
  const periodBar = (
    <>
      <FilterChips
        inset={0}
        options={periods.map((p) => ({ ...p, label: t(p.label) }))}
        value={period}
        onChange={setPeriod}
      />
      <Reveal show={period === 'custom'}>
        <View style={kit.row}>
          <View style={st.date}>
            <LabeledField
              label={t('fFrom')}
              value={from}
              onChangeText={setFrom}
              placeholder="2026-01-01"
              maxLength={10}
            />
          </View>
          <View style={st.date}>
            <LabeledField label={t('fTo')} value={to} onChangeText={setTo} placeholder="2026-01-31" maxLength={10} />
          </View>
        </View>
        <Reveal show={query === null}>
          <Muted>{t('fRangeHint')}</Muted>
        </Reveal>
      </Reveal>
    </>
  );
  return (
    <View style={st.page}>
      {/* Underline tabs (design v1.9 x03): tabs never read as a filter. */}
      <View style={st.tabs}>
        <Tabs
          tabs={[
            { key: 'report' as Tab, label: t('fFinance') },
            { key: 'tax' as Tab, label: t('tTaxSection') },
            { key: 'payee' as Tab, label: t('cPayeeTitle') },
          ]}
          value={tab}
          onChange={setTab}
        />
      </View>
      {/* A new tab fades in under its own key instead of cutting in (design spec 9). */}
      <Reveal key={tab} show style={st.tabBody}>
        {tab === 'payee' ? (
          <PayoutAccountsScreen />
        ) : (
          <Screen>
            {tab === 'tax' ? <TaxMonths /> : null}
            {periodBar}
            {tab === 'report' ? <Report query={query} /> : <TaxSection query={query} />}
          </Screen>
        )}
      </Reveal>
    </View>
  );
}

function Report({ query }: { query: Query | null }) {
  const { t } = useT();
  const summary = usePeriodQuery([REPORT_KEY, 'summary'], query, financeSummary);
  const expired = usePeriodQuery([REPORT_KEY, 'expired'], query, financeExpiredRequests);
  // Version 1 has no partners: the payout trend, the partner table and the service bars stay hidden while the team
  // app is off (design v1.9 x03 draws the twelve figures only).
  const teamApp = useAdmin(['features'], adminFeatures).data?.features?.team_app === true;
  return (
    <>
      <Loaded query={summary}>
        {(d) => (
          <>
            <Kpis summary={d} expired={expired.data?.count ?? null} />
            <Muted>{t('fVatNote')}</Muted>
          </>
        )}
      </Loaded>
      {teamApp ? <PartnerViews query={query} /> : null}
      <Exports query={query} />
    </>
  );
}

/** The views for a business with partners (team app on): trend with payouts, partners, services. */
function PartnerViews({ query }: { query: Query | null }) {
  const { t } = useT();
  const [grain, setGrain] = useState<Grain>('day30');
  const series = usePeriodQuery([REPORT_KEY, 'series'], GRAIN_QUERY[grain], financeSeries);
  const partners = usePeriodQuery([REPORT_KEY, 'partners'], query, financePartners);
  const services = usePeriodQuery([REPORT_KEY, 'services'], query, financeServices);
  return (
    <>
      <Card title={t('fTrend')}>
        <FilterChips
          inset={0}
          options={[
            { key: 'day30' as Grain, label: t('fRangeDays', { n: 30 }) },
            { key: 'day90' as Grain, label: t('fRangeDays', { n: 90 }) },
            { key: 'week' as Grain, label: t('fPeriodWeek') },
            { key: 'month' as Grain, label: t('fPeriodMonth') },
          ]}
          value={grain}
          onChange={setGrain}
        />
        <Loaded query={series}>{(d) => <Trend series={rows(d)} />}</Loaded>
      </Card>
      <Loaded query={partners}>{(d) => <Partners partners={rows(d)} />}</Loaded>
      <Loaded query={services}>{(d) => <Services services={rows(d)} />}</Loaded>
    </>
  );
}

/** The twelve figures of design x03 (결제 요청 만료 included), low one-line tiles four to a row. */
function Kpis({ summary, expired }: { summary: Json; expired: number | null }) {
  const { t, won } = useT();
  const m = methodGroups(rows(summary.payment_methods));
  const tiles: [MessageKey, string][] = [
    ['fGross', won(n(summary, 'gross'))],
    ['fNetRevenue', won(n(summary, 'net_revenue'))],
    ['fRefunds', won(n(summary, 'refunds'))],
    ['discount', won(n(summary, 'discount'))],
    ['fPayCount', t('pJobsCount', { n: m.count })],
    ['fAov', won(n(summary, 'avg_order_value'))],
    ['fCancelRate', bpsPercent(n(summary, 'cancellation_bps'))],
    ['fVatEstimate', won(n(summary, 'vat_estimate'))],
    ['fCard', won(m.card)],
    ['fEasyPay', won(m.easy)],
    ['apMethodVirtual', won(m.virtual)],
    // 결제 요청 만료 has its own read; a consultant's 403 or a slow answer leaves the tile out.
    ...(expired === null ? [] : [['fExpiredRequests', t('pJobsCount', { n: expired })] as [MessageKey, string]]),
    ...(m.other > 0 ? [['fOtherPay', won(m.other)] as [MessageKey, string]] : []),
    // deposit_mode percent: what came in as 예약금 and as 잔금, shown once there is any.
    ...(['deposit', 'balance'] as const)
      .map((k) => [`finPayKind_${k}` as MessageKey, kindAmount(summary, k)] as const)
      .filter(([, v]) => v > 0)
      .map(([label, v]) => [label, won(v)] as [MessageKey, string]),
  ];
  return (
    <View style={st.kpis}>
      {tiles.map(([label, value]) => (
        <View key={label} style={st.kpi} accessible accessibilityLabel={`${t(label)} ${value}`}>
          <Txt variant="small" color={light.inkMuted} style={st.kpiLabel}>
            {t(label)}
          </Txt>
          <Txt weight="700" style={st.kpiValue}>
            {value}
          </Txt>
        </View>
      ))}
    </View>
  );
}

const NET = statusHues.requested.text;
const FEE = statusHues.consult.text;
const PAID = statusHues.paid.text;
const BAR_HEIGHT = 140;

/** Net revenue, platform fee and paid-out per bucket as grouped bars, all on one scale. */
function Trend({ series }: { series: Json[] }) {
  const { t, won } = useT();
  const has = series.some((p) => n(p, 'gross') > 0 || payout(p, 'paid') > 0);
  if (!has) return <Muted>{t('fNoRecords')}</Muted>;
  const top = Math.max(1, ...series.flatMap((p) => [n(p, 'net_revenue'), n(p, 'platform_fee'), payout(p, 'paid')]));
  const h = (v: number) => Math.max(0, Math.round((v / top) * BAR_HEIGHT));
  return (
    <>
      <ScrollView horizontal contentContainerStyle={st.bars}>
        {series.map((p) => (
          <View
            key={str(p.key)}
            style={st.bucket}
            accessible
            accessibilityLabel={`${str(p.key)} ${t('fNetRevenue')} ${won(n(p, 'net_revenue'))}, ${t('fPlatformFee')} ${won(n(p, 'platform_fee'))}, ${t('fPaidOut')} ${won(payout(p, 'paid'))}`}
          >
            <View style={[st.bar, { height: h(n(p, 'net_revenue')), backgroundColor: NET }]} />
            <View style={[st.bar, { height: h(n(p, 'platform_fee')), backgroundColor: FEE }]} />
            <View style={[st.bar, { height: h(payout(p, 'paid')), backgroundColor: PAID }]} />
          </View>
        ))}
      </ScrollView>
      <View style={kit.row}>
        {(
          [
            ['fNetRevenue', NET],
            ['fPlatformFee', FEE],
            ['fPaidOut', PAID],
          ] as const
        ).map(([label, color]) => (
          <View key={label} style={st.legend}>
            <View style={[st.swatch, { backgroundColor: color }]} />
            <Txt variant="small">{t(label)}</Txt>
          </View>
        ))}
      </View>
    </>
  );
}

/** A bar of `value` against `max`: the 결제수단 mix and the 서비스별 매출 rows. */
function Meter({ label, value, max, text }: { label: string; value: number; max: number; text: string }) {
  return (
    <View style={st.meterRow} accessible accessibilityLabel={`${label} ${text}`}>
      <Txt variant="small" style={st.meterLabel} numberOfLines={1}>
        {label}
      </Txt>
      <View style={st.track}>
        <View style={[st.fill, { width: `${max > 0 ? Math.round((value * 100) / max) : 0}%` }]} />
      </View>
      <Txt variant="label" style={st.meterValue}>
        {text}
      </Txt>
    </View>
  );
}

function Partners({ partners }: { partners: Json[] }) {
  const { t, won } = useT();
  const head = ['fColPartner', 'fColJobs', 'fColSettled', 'fColFee', 'fColNet', 'fPaidOut', 'fPendingOut'] as const;
  return (
    <Card title={t('fByPartner')}>
      {partners.length === 0 ? (
        <Muted>{t('fNoRecords')}</Muted>
      ) : (
        // Scrolls sideways on a phone, with its bar showing and room after the last column (정산 총액 원 never cut).
        <ScrollView horizontal showsHorizontalScrollIndicator contentContainerStyle={st.tableScroll}>
          <View style={st.table}>
            <DataRow cells={head.map((k, i) => ({ text: t(k), flex: i === 0 ? 2 : 1, muted: true }))} />
            {partners.map((p) => (
              <DataRow
                key={str(p.pro_id)}
                cells={[
                  { text: [str(p.name), str(p.team_name)].filter(Boolean).join(' · ') || '-', flex: 2 },
                  { text: String(n(p, 'jobs')) },
                  { text: won(n(p, 'settled_gross')) },
                  { text: won(n(p, 'fee')) },
                  { text: won(n(p, 'net')) },
                  { text: won(n(p, 'paid')) },
                  { text: won(n(p, 'pending')) },
                ]}
              />
            ))}
          </View>
        </ScrollView>
      )}
    </Card>
  );
}

function Services({ services }: { services: Json[] }) {
  const { t, won, service } = useT();
  const max = Math.max(1, ...services.map((x) => n(x, 'gross')));
  return (
    <Card title={t('fByService')}>
      {services.length === 0 ? <Muted>{t('fNoRecords')}</Muted> : null}
      {services.map((x) => (
        <Meter
          key={str(x.service_code)}
          label={service(str(x.service_code))}
          value={n(x, 'gross')}
          max={max}
          text={won(n(x, 'gross'))}
        />
      ))}
    </Card>
  );
}

function Exports({ query }: { query: Query | null }) {
  const { t } = useT();
  const api = useApi();
  const { save, busy } = useExport();
  const kinds: [string, MessageKey][] = [
    ['ledger', 'fExportLedger'],
    ['settlements', 'fExportSettlements'],
    ['monthly', 'fExportMonthly'],
  ];
  return (
    <Card title={t('fExportTitle')}>
      <View style={kit.row}>
        {kinds.map(([kind, label]) => (
          <SecondaryButton
            key={kind}
            label={t(label)}
            onPress={() => {
              if (query) void save(() => financeExport(api, kind, query), `${kind}.csv`);
            }}
            disabled={busy || !query}
          />
        ))}
      </View>
    </Card>
  );
}

const st = StyleSheet.create({
  page: { flex: 1, gap: space.sm, paddingTop: space.sm },
  tabBody: { flex: 1 },
  tabs: { paddingHorizontal: space.xl },
  date: { flex: 1, minWidth: 140 },
  // Design admin.metric: 10/14 padding, radius 10, four columns, gap 8, label 12 text500, value 17/700.
  kpis: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  kpi: {
    flexGrow: 1,
    flexBasis: '23%',
    minWidth: 160,
    paddingVertical: 10,
    paddingHorizontal: 14,
    borderRadius: radii.chip,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
    gap: 2,
  },
  kpiLabel: { fontSize: 12 },
  kpiValue: { fontSize: 17, lineHeight: 24 },
  bars: { alignItems: 'flex-end', gap: space.xs, height: BAR_HEIGHT, minWidth: '100%' },
  bucket: { flexDirection: 'row', alignItems: 'flex-end', gap: 1, minWidth: 12, flexGrow: 1 },
  bar: { flex: 1, minWidth: 3, borderTopLeftRadius: 2, borderTopRightRadius: 2 },
  legend: { flexDirection: 'row', alignItems: 'center', gap: space.xs },
  swatch: { width: 10, height: 10, borderRadius: 2 },
  meterRow: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  meterLabel: { width: 110, flexShrink: 1 },
  track: { flex: 1, height: 14, borderRadius: 6, backgroundColor: light.line, overflow: 'hidden' },
  fill: { height: '100%', borderRadius: 6, backgroundColor: light.brand },
  meterValue: { minWidth: 100, textAlign: 'right' },
  table: { minWidth: 720 },
  tableScroll: { paddingRight: space.lg, paddingBottom: space.sm },
});

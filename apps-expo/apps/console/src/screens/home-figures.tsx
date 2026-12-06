// 홈 › 실적: today, this week and this month against the same days of the period before, with 14 days of bars under
// the counts that have them. Money tiles (매출, 환불, 평균 결제액) only when the server sends money (admins).

import { router } from 'expo-router';
import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import type { DashboardHome, HomePeriod } from '@uzipsa/api';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, Txt, light, radii, space, MIN_TOUCH } from '@uzipsa/ui';
import { CountUp, GlassTabs, useGlass } from '@uzipsa/ui/src/glass';

import { Card } from '../kit';

export type PeriodTab = 'today' | 'week' | 'month';
const PREV: Record<PeriodTab, 'yesterday' | 'prev_week' | 'prev_month'> = {
  today: 'yesterday',
  week: 'prev_week',
  month: 'prev_month',
};
const VS: Record<PeriodTab, MessageKey> = { today: 'hmVsToday', week: 'hmVsWeek', month: 'hmVsMonth' };
const SPARK_HEIGHT = 28;
const TABS_MAX = 420;

export type Change = { kind: 'up' | 'down' | 'same' | 'new'; pct: number };

/** Change against the period before, in whole percent; from nothing to something is "new". */
export function change(cur: number, prev: number): Change {
  if (cur === prev) return { kind: 'same', pct: 0 };
  if (prev === 0) return { kind: 'new', pct: 0 };
  return { kind: cur > prev ? 'up' : 'down', pct: Math.round((Math.abs(cur - prev) / prev) * 100) };
}

/** Whole percent of paid consultations; null without any. */
export const conversion = (p: HomePeriod) => (p.consults > 0 ? Math.round((p.converted / p.consults) * 100) : null);

/** Average payment; null without money or payments. */
export const average = (p: HomePeriod) => (p.revenue === null || p.paid === 0 ? null : Math.round(p.revenue / p.paid));

type Daily = DashboardHome['daily'][number];

export interface Tile {
  label: MessageKey;
  cur: number | null;
  prev: number | null;
  text: (v: number) => string;
  href: string;
  spark?: (d: Daily) => number | null;
}

/** The tiles a viewer sees: money ones only when the server sent money. */
export function tiles(cur: HomePeriod, prev: HomePeriod, t: T, won: (n: number) => string): Tile[] {
  const count = (n: number) => t('hmCount', { n });
  const all: Tile[] = [
    {
      label: 'hmKConsults',
      cur: cur.consults,
      prev: prev.consults,
      text: count,
      href: '/schedule?stage=consult',
      spark: (d) => d.consults,
    },
    {
      label: 'hmKPaid',
      cur: cur.paid,
      prev: prev.paid,
      text: count,
      href: '/schedule?stage=paid',
      spark: (d) => d.paid,
    },
    { label: 'hmKRevenue', cur: cur.revenue, prev: prev.revenue, text: won, href: '/finance', spark: (d) => d.revenue },
    { label: 'hmKRefunds', cur: cur.refunds, prev: prev.refunds, text: won, href: '/finance' },
    { label: 'hmKAvg', cur: average(cur), prev: average(prev), text: won, href: '/finance' },
    {
      label: 'hmKConversion',
      cur: conversion(cur),
      prev: conversion(prev),
      text: (v) => `${v}%`,
      href: '/schedule?stage=paid',
    },
    {
      label: 'hmKCustomers',
      cur: cur.customers,
      prev: prev.customers,
      text: (n) => t('hmCount', { n }),
      href: '/customers',
    },
    { label: 'hmKCoupons', cur: cur.coupons, prev: prev.coupons, text: count, href: '/marketing' },
  ];
  const money = cur.revenue !== null;
  return all.filter((x) => money || !['hmKRevenue', 'hmKRefunds', 'hmKAvg'].includes(x.label));
}

export function changeText(t: T, c: Change): string {
  if (c.kind === 'up') return t('hmUp', { pct: c.pct });
  if (c.kind === 'down') return t('hmDown', { pct: c.pct });
  return t(c.kind === 'new' ? 'hmNew' : 'hmSame');
}

export function Figures({ home }: { home: DashboardHome }) {
  const { t, won } = useT();
  const [tab, setTab] = useState<PeriodTab>('today');
  const { tier } = useGlass();
  const list = tiles(home.periods[tab], home.periods[PREV[tab]], t, won);
  const options = [
    { key: 'today' as const, label: t('hmToday') },
    { key: 'week' as const, label: t('hmWeek') },
    { key: 'month' as const, label: t('hmMonth') },
  ];
  return (
    <Card title={t('hmFigures')}>
      {tier === 'S' ? (
        <FilterChips inset={0} options={options} value={tab} onChange={setTab} />
      ) : (
        // On glass: one glass pill whose chosen tab slides.
        <View style={s.tabs}>
          <GlassTabs tabs={options} value={tab} onChange={setTab} />
        </View>
      )}
      <Txt variant="small" color={light.inkMuted}>
        {t(VS[tab])}
      </Txt>
      <View style={s.grid}>
        {list.map((x) => (
          <TileView key={x.label} tile={x} daily={home.daily} />
        ))}
      </View>
    </Card>
  );
}

function TileView({ tile, daily }: { tile: Tile; daily: Daily[] }) {
  const { t } = useT();
  const value = tile.cur === null ? '–' : tile.text(tile.cur);
  const delta = tile.cur !== null && tile.prev !== null ? change(tile.cur, tile.prev) : null;
  const tone = delta?.kind === 'down' ? light.danger : delta?.kind === 'same' ? light.inkMuted : light.brand;
  const label = t(tile.label);
  const glass = useGlass().tier !== 'S';
  return (
    <Pressable
      accessibilityRole="link"
      accessibilityLabel={[label, value, delta ? changeText(t, delta) : ''].filter(Boolean).join(', ')}
      onPress={() => router.push(tile.href)}
      style={({ hovered }) => [s.tile, glass ? s.tileGlass : null, hovered ? s.hover : null]}
    >
      <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
        {label}
      </Txt>
      {/* The figure counts up when it appears and rolls to the new one when the period changes. */}
      {tile.cur === null ? (
        <Txt variant="title" weight="700">
          {value}
        </Txt>
      ) : (
        <CountUp variant="title" weight="700" value={tile.cur} format={tile.text} />
      )}
      {delta ? (
        <Txt variant="small" weight="600" color={tone}>
          {changeText(t, delta)}
        </Txt>
      ) : null}
      {tile.spark ? <Spark label={label} daily={daily} pick={tile.spark} /> : null}
    </Pressable>
  );
}

/** 14 small bars, today last and in the brand colour. */
function Spark({ label, daily, pick }: { label: string; daily: Daily[]; pick: (d: Daily) => number | null }) {
  const { t } = useT();
  const values = daily.map((d) => pick(d) ?? 0);
  const top = Math.max(1, ...values);
  return (
    <View accessible accessibilityLabel={t('hmTrend', { label })} style={s.spark}>
      {values.map((v, i) => (
        <View
          key={daily[i]?.date ?? i}
          style={[
            s.bar,
            { height: Math.max(2, Math.round((v / top) * SPARK_HEIGHT)) },
            { backgroundColor: i === values.length - 1 ? light.brand : light.fill },
          ]}
        />
      ))}
    </View>
  );
}

const s = StyleSheet.create({
  tabs: { maxWidth: TABS_MAX },
  grid: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  tile: {
    flexGrow: 1,
    flexBasis: 150,
    minHeight: MIN_TOUCH,
    gap: 2,
    padding: space.md,
    borderRadius: radii.tile,
    borderWidth: StyleSheet.hairlineWidth,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  // On a glass card: frosted tiles with a white rim and a cut line along the bottom.
  tileGlass: {
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.95)',
    backgroundColor: 'rgba(255,255,255,0.6)',
    boxShadow: '0 1px 3px rgba(23,35,44,0.06), inset 0 -1px 0 rgba(120,140,168,0.22)',
  },
  hover: { backgroundColor: light.surfaceHigh },
  spark: { flexDirection: 'row', alignItems: 'flex-end', gap: 2, height: SPARK_HEIGHT, marginTop: space.xs },
  bar: { flex: 1, borderTopLeftRadius: 2, borderTopRightRadius: 2 },
});

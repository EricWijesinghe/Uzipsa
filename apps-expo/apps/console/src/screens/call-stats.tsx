// 상담 전화 통계 and 예약 연결 (M4.2, feature.call_desk). 통계: calls received, answered and missed, answer rate, talk
// time, callers, and the CLEANUS orders they brought, per desk, inflow source, brand, 050 number and hour, with a CSV
// (step-up; no caller numbers). 예약 연결: each CLEANUS order in the range and the call that brought the customer.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  callAttribution,
  callStats,
  exportCallStats,
  useApi,
  type AttributedOrder,
  type CallMeasures,
} from '@uzipsa/api';
import { formatKoreanPhone, seoulDate, timeLabel } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { DataRow, FilterChips, InfoRow, SecondaryButton, StatusPill, Txt, light, space } from '@uzipsa/ui';

import { saveBlob } from '../files';
import { Card, Loaded, Muted, Screen, useAdmin, useRun } from '../kit';
import { rangeFor, type RangeKey } from './crew';

const GROUPS: { key: 'by_staff' | 'by_source' | 'by_brand' | 'by_number'; title: MessageKey; unnamed: MessageKey }[] = [
  { key: 'by_staff', title: 'clByStaff', unnamed: 'clNoStaff' },
  { key: 'by_source', title: 'clBySource', unnamed: 'clNoSource' },
  { key: 'by_brand', title: 'clByBrand', unnamed: 'clNoBrand' },
  { key: 'by_number', title: 'clByNumber', unnamed: 'clNoNumber' },
];

/** "62%" / "1분 5초": the rate and the average talk time as staff read them. */
export const percent = (rate: number) => `${Math.round(rate * 100)}%`;
export const talkTime = (t: T, sec: number) =>
  sec >= 60 ? t('clMinSec', { m: Math.floor(sec / 60), s: sec % 60 }) : t('clSeconds', { n: sec });

function useRange() {
  const { t } = useT();
  const [range, setRange] = useState<RangeKey>('7d');
  const [from, to] = rangeFor(range, seoulDate());
  const chips = (
    <>
      <FilterChips
        inset={0}
        options={[
          { key: '7d' as RangeKey, label: t('crwRange7') },
          { key: 'month' as RangeKey, label: t('crwRangeMonth') },
          { key: 'last_month' as RangeKey, label: t('crwRangeLastMonth') },
        ]}
        value={range}
        onChange={setRange}
      />
      <Muted>{t('crwRangeLabel', { from, to })}</Muted>
    </>
  );
  return { from, to, chips };
}

export function CallStatsView() {
  const { t, won } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const { from, to, chips } = useRange();
  const stats = useAdmin(['calls', 'stats', from, to], (a) => callStats(a, from, to));
  const download = async () => {
    const blob = await run(() => exportCallStats(api, from, to), { done: 'clExported' });
    if (blob) saveBlob(blob, `calls-${from}-${to}.csv`);
  };
  return (
    <Screen>
      {chips}
      <Loaded query={stats}>
        {(d) => (
          <>
            <Card
              title={t('clTotals')}
              right={<SecondaryButton label={t('clExport')} onPress={() => void download()} disabled={busy} />}
            >
              <InfoRow label={t('clReceived')} value={String(d.total.received)} strong />
              <InfoRow
                label={t('clAnswerRate')}
                value={`${percent(d.total.answer_rate)} · ${t('clAnsweredMissed', { answered: d.total.answered, missed: d.total.missed })}`}
              />
              <InfoRow label={t('clAvgTalk')} value={talkTime(t, d.total.avg_talk_sec)} />
              <InfoRow label={t('clLeads')} value={String(d.total.leads)} />
              {d.attribution ? (
                <InfoRow label={t('clBooked')} value={`${d.total.booked} · ${won(d.total.revenue)}`} />
              ) : (
                <Muted>{t('clNoBridge')}</Muted>
              )}
            </Card>
            {GROUPS.map((g) => (
              <Card key={g.key} title={t(g.title)}>
                <Table rows={d[g.key]} unnamed={t(g.unnamed)} booked={d.attribution} />
              </Card>
            ))}
            <Card title={t('clByHour')}>
              <Table
                rows={d.by_hour
                  .filter((h) => h.received > 0)
                  .map((h) => ({ ...h, name: t('clHour', { h: Number(h.id) }) }))}
                unnamed=""
                booked={d.attribution}
              />
            </Card>
          </>
        )}
      </Loaded>
    </Screen>
  );
}

function Table({ rows, unnamed, booked }: { rows: CallMeasures[]; unnamed: string; booked: boolean }) {
  const { t, won } = useT();
  if (rows.length === 0) return <Muted>{t('clNoCalls')}</Muted>;
  const head = [
    { text: '', flex: 3 },
    { text: t('clReceived'), flex: 1, muted: true },
    { text: t('clAnswerRate'), flex: 1, muted: true },
    { text: t('clLeads'), flex: 1, muted: true },
    ...(booked ? [{ text: t('clBooked'), flex: 2, muted: true }] : []),
  ];
  return (
    <>
      <DataRow cells={head} />
      {rows.map((r) => (
        <DataRow
          key={String(r.id ?? r.name ?? 'none')}
          cells={[
            { text: r.name ?? unnamed, flex: 3 },
            { text: String(r.received), flex: 1 },
            { text: percent(r.answer_rate), flex: 1 },
            { text: String(r.leads), flex: 1 },
            ...(booked ? [{ text: `${r.booked} · ${won(r.revenue)}`, flex: 2 }] : []),
          ]}
        />
      ))}
    </>
  );
}

export function CallAttribution() {
  const { t } = useT();
  const { from, to, chips } = useRange();
  const data = useAdmin(['calls', 'attribution', from, to], (a) => callAttribution(a, from, to));
  return (
    <Screen>
      {chips}
      <Loaded query={data}>
        {(d) =>
          !d.configured ? (
            <Card>
              <Muted>{t('clNoBridge')}</Muted>
            </Card>
          ) : (
            <Card title={t('clAttrSummary', { matched: d.matched, unmatched: d.unmatched })}>
              {d.items.length === 0 ? (
                <Muted>{t('clNoOrders')}</Muted>
              ) : (
                d.items.map((o) => <OrderRow key={o.uuid} o={o} />)
              )}
            </Card>
          )
        }
      </Loaded>
    </Screen>
  );
}

function OrderRow({ o }: { o: AttributedOrder }) {
  const { t, won, lang } = useT();
  const c = o.first_call;
  return (
    <View style={s.order}>
      <View style={s.line}>
        <StatusPill
          tone={o.canceled ? 'cancelled' : c ? 'paid' : 'done'}
          label={o.canceled ? t('clCanceled') : o.status}
        />
        <Txt weight="700" style={s.grow}>
          {[o.ordered_at.slice(0, 10), o.quote_amount === null ? '' : won(o.quote_amount)].filter(Boolean).join(' · ')}
        </Txt>
        {o.creator_name ? <Muted>{o.creator_name}</Muted> : null}
      </View>
      {c ? (
        <Muted>
          {[
            t('clFirstCall', { at: `${c.started_at.slice(0, 10)} ${timeLabel(c.started_at, lang)}` }),
            c.caller ? formatKoreanPhone(c.caller) : t('clWithheld'),
            c.inflow_source_name,
            c.brand_name,
            c.staff_name,
          ]
            .filter(Boolean)
            .join(' · ')}
        </Muted>
      ) : (
        <Muted>{t('clNoCallMatched')}</Muted>
      )}
    </View>
  );
}

const s = StyleSheet.create({
  order: {
    gap: space.xs,
    paddingVertical: space.md,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  line: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  grow: { flex: 1, minWidth: 0 },
});

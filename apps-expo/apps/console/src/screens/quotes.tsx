// 견적 데스크 (x06, design v1.9): the requests priced from the customer's answers (입주 · 이사 · 집 전체) still open
// (status 0), as a read-only table: request, the answers in one line, the estimate and the stage. Chips: 답장 기다림 (in
// consultation, with the count), 결제 요청 보냄, 전체. A row opens its chat in 상담함, where the payment request is sent.

import { router } from 'expo-router';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminBookings, type AdminBookingQuery, type Booking } from '@uzipsa/api';
import { dateLabel, v1Stage, STAGE_KEYS } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { EmptyState, FilterChips, Icon, StatusPill, Txt, light, space } from '@uzipsa/ui';

import { Loaded, MoreButton, Screen, str, useAdminPages } from '../kit';
import { Table, Td, Tr } from './table';

/** The services priced from the customer's answers. */
export const QUOTE_SERVICES = ['move_in', 'move_out', 'move', 'whole_home'] as const;

/** Server query: open requests (status 0) of every date, optionally one service and a search. */
export function quoteQuery(service: string, q: string): AdminBookingQuery {
  return { status: 0, service: service || null, q: q.trim() || null };
}

type Filter = 'waiting' | 'requested' | 'all';

const TYPE_KEYS: Record<string, MessageKey> = {
  standard: 'type_standard',
  same_day_move: 'type_same_day_move',
  some_luggage_left: 'type_some_luggage_left',
  normal_move_in: 'type_normal_move_in',
  after_interior: 'type_after_interior',
};
const LAYOUT_KEYS: Record<string, MessageKey> = {
  studio: 'layout_studio',
  one_and_half: 'dfLayoutOneHalf',
  two_rooms: 'dfLayoutTwo',
  three_rooms: 'dfLayoutThree',
  four_plus: 'dfLayoutFour',
};

/** The answers in one line, as the customer's estimate page words them ("일반 입주 · 짐 없음 · 방 3개 · …"). */
export function answersLine(t: T, raw: unknown): string {
  const a = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>;
  const parts: string[] = [];
  const type = TYPE_KEYS[str(a.cleaning_type)];
  if (type) parts.push(t(type));
  if (a.luggage) parts.push(t(`luggage_${str(a.luggage)}` as MessageKey));
  const layout = LAYOUT_KEYS[str(a.layout)];
  if (layout) parts.push(t(layout));
  if (typeof a.duplex === 'boolean') parts.push(t(a.duplex ? 'v9DuplexYes' : 'v9DuplexNo'));
  if (typeof a.bathrooms === 'number') parts.push(t('v9Bathrooms', { n: a.bathrooms }));
  if (typeof a.balconies === 'number') parts.push(t('v9Balconies', { n: a.balconies }));
  if (a.elevator === true) parts.push(t('v9ElevatorYes'));
  if (a.elevator === false)
    parts.push(`${t('v9ElevatorNo')} · ${t(a.floor_3_or_higher === true ? 'v9Floor3' : 'v9Floor12')}`);
  return parts.join(' · ');
}

/** "윤태윤 · 희망 11월 25일 오전". */
function whoLine(t: T, b: Booking & { customer_name?: string | null }, lang: 'ko' | 'en') {
  const day = dateLabel(b.visit_date, lang).replace(/ \(.+\)$/, '');
  const half = b.start_hour < 12 ? t('v9Morning') : t('v9Afternoon');
  return [str(b.customer_name), `${t('v9Wished', { day })} ${half}`].filter(Boolean).join(' · ');
}

export default function QuotesScreen() {
  const { t, service, won, lang } = useT();
  const [filter, setFilter] = useState<Filter>('waiting');
  const query = quoteQuery('', '');
  const pages = useAdminPages(['bookings', 'quotes', query], (api, cursor) => adminBookings(api, { ...query, cursor }));
  return (
    <Screen max={1100}>
      <Loaded query={pages}>
        {() => {
          const quotes = pages.rows.filter((b) => (QUOTE_SERVICES as readonly string[]).includes(b.service_code));
          const waiting = quotes.filter((b) => v1Stage(b) === 'consult');
          const shown =
            filter === 'waiting'
              ? waiting
              : filter === 'requested'
                ? quotes.filter((b) => v1Stage(b) === 'requested')
                : quotes;
          return (
            <>
              <FilterChips
                inset={0}
                wrap
                options={[
                  { key: 'waiting' as const, label: t('v9QuoteWaiting', { n: waiting.length }) },
                  { key: 'requested' as const, label: t('v9QuoteRequested') },
                  { key: 'all' as const, label: t('v9QuoteAll') },
                ]}
                value={filter}
                onChange={setFilter}
              />
              {shown.length === 0 ? (
                <EmptyState message={t('cNoResults')} />
              ) : (
                <Table>
                  <Tr head>
                    <Td head flex={2}>
                      {t('v9ColRequest')}
                    </Td>
                    <Td head flex={3}>
                      {t('v9ColAnswers')}
                    </Td>
                    <Td head>{t('v9ColEstimateAmount')}</Td>
                    <Td head width={96} end>
                      {t('v9ColStatus')}
                    </Td>
                  </Tr>
                  {shown.map((b) => {
                    const stage = v1Stage(b);
                    const price = b.final_price ?? b.estimate;
                    const open = () =>
                      router.push(
                        b.thread_id
                          ? `/inbox?thread=${encodeURIComponent(b.thread_id)}`
                          : `/schedule?booking=${encodeURIComponent(b.id)}`,
                      );
                    return (
                      <Tr key={b.id} label={b.number} onPress={open}>
                        <Td flex={2}>
                          <View style={s.req}>
                            <Icon id={`svc_${b.service_code}`} size={28} />
                            <View style={s.grow}>
                              <Txt style={s.cell}>{`${b.number} · ${service(b.service_code)}`}</Txt>
                              <Txt variant="small" color={light.inkMuted}>
                                {whoLine(t, b, lang)}
                              </Txt>
                            </View>
                          </View>
                        </Td>
                        <Td flex={3}>
                          <Txt variant="small">{answersLine(t, b.answers)}</Txt>
                        </Td>
                        <Td strong>{price == null ? '-' : won(price)}</Td>
                        <Td width={96} end>
                          <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
                        </Td>
                      </Tr>
                    );
                  })}
                </Table>
              )}
              <MoreButton pages={pages} />
              <Txt variant="small" color={light.inkMuted}>
                {t('v9QuoteNote2')}
              </Txt>
            </>
          );
        }}
      </Loaded>
    </Screen>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1, minWidth: 0 },
  req: { flexDirection: 'row', alignItems: 'center', gap: 10, paddingVertical: space.sm },
  cell: { fontSize: 14, lineHeight: 20 },
});

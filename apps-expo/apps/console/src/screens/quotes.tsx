// 견적 데스크 (M5.2c, from the previous console): move-in/move-out requests still in consultation or waiting for
// payment (status 0), every date, under their visit day. A row opens the booking detail, where the final price is sent.

import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { adminBookings, type AdminBookingQuery } from '@uzipsa/api';
import { seoulDate } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { EmptyState, Field, FilterChips, Txt, light, space } from '@uzipsa/ui';

import { Loaded, MoreButton, Reveal, useAdminPages, useDetailOpen, useWide } from '../kit';
import { BookingDetail } from './booking-detail';
import { BookingRow, byDay, dayHeader } from './schedule';

/** The services that need a quote before a price, as the previous console listed them. */
export const QUOTE_SERVICES = ['move_out', 'move_in'] as const;

/** Server query: open requests (status 0) of every date, optionally one service and a search. */
export function quoteQuery(service: string, q: string): AdminBookingQuery {
  return { status: 0, service: service || null, q: q.trim() || null };
}

export default function QuotesScreen() {
  const wide = useWide();
  const { t } = useT();
  const [selected, setSelected] = useState<string | null>(null);
  useDetailOpen(!wide && selected !== null);
  const list = <QuoteList selected={selected} onSelect={setSelected} />;
  if (!wide) return selected ? <BookingDetail id={selected} onBack={() => setSelected(null)} /> : list;
  return (
    <View style={s.split}>
      <View style={s.grow}>{list}</View>
      <View style={s.side}>
        {selected ? (
          <BookingDetail id={selected} onBack={() => setSelected(null)} key={selected} />
        ) : (
          <EmptyState message={t('cSelectBooking')} />
        )}
      </View>
    </View>
  );
}

function QuoteList({ selected, onSelect }: { selected: string | null; onSelect: (id: string) => void }) {
  const { t, service, lang } = useT();
  const wide = useWide();
  const [typed, setTyped] = useState('');
  const [q, setQ] = useState('');
  const [code, setCode] = useState('');
  const query = quoteQuery(code, q);
  const pages = useAdminPages(['bookings', 'quotes', query], (api, cursor) => adminBookings(api, { ...query, cursor }));
  const today = seoulDate();
  return (
    <ScrollView contentContainerStyle={s.body}>
      <Field
        value={typed}
        onChangeText={setTyped}
        placeholder={t('cSearch')}
        accessibilityLabel={t('cSearch')}
        returnKeyType="search"
        onSubmitEditing={() => setQ(typed)}
      />
      <FilterChips
        inset={0}
        wrap={wide}
        options={[{ key: '', label: t('cAllServices') }, ...QUOTE_SERVICES.map((c) => ({ key: c, label: service(c) }))]}
        value={code}
        onChange={setCode}
      />
      <Loaded query={pages}>
        {() => (
          <>
            <Reveal show={pages.rows.length === 0}>
              <EmptyState message={t('cNoResults')} />
            </Reveal>
            {byDay(pages.rows).map((day) => (
              <View key={day.date}>
                <Txt variant="label" color={light.inkSoft} style={s.dayHead} accessibilityRole="header">
                  {dayHeader(t, day.date, today, lang)}
                </Txt>
                {day.rows.map((b) => (
                  <BookingRow key={b.id} b={b} selected={b.id === selected} onPress={() => onSelect(b.id)} />
                ))}
              </View>
            ))}
            <MoreButton pages={pages} />
          </>
        )}
      </Loaded>
    </ScrollView>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1 },
  split: { flex: 1, flexDirection: 'row' },
  side: { width: 420, borderLeftWidth: 1, borderLeftColor: light.line, backgroundColor: light.surface },
  body: { padding: space.lg, gap: space.sm },
  dayHead: { paddingTop: space.md, paddingBottom: space.xs },
});

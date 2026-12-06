// 고객 (x01): search by name or phone, paged; a row opens the customer's detail (x01a, design v1.9): phone, join date
// and their bookings, each opening 예약 상세. The detail only reads: customers change their own details in the app.

import { router } from 'expo-router';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminBookings, adminCustomers, type Booking, type Json } from '@uzipsa/api';
import { dateLabel, formatKoreanPhone, phoneDigits, v1Stage, STAGE_KEYS } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { EmptyState, Field, Icon, ListRow, StatusPill, TextButton, Txt, light, space } from '@uzipsa/ui';

import { Card, Loaded, MoreButton, Screen, str, useAdmin, useAdminPages, useDetailParam } from '../kit';
import { Table, Td, Tr } from './table';

/** "010-1234-5678 · 가입 11월 2일 (월)". */
export function customerSubtitle(t: T, c: Json, lang: 'ko' | 'en'): string {
  const joined =
    typeof c.created_at === 'string' ? `${t('cJoined')} ${dateLabel(c.created_at.slice(0, 10), lang)}` : '';
  return [formatKoreanPhone(str(c.phone)), joined].filter(Boolean).join(' · ');
}

export default function CustomersScreen() {
  const { t, lang } = useT();
  const [typed, setTyped] = useState('');
  const [q, setQ] = useState('');
  const pages = useAdminPages(['customers', q], (api, cursor) => adminCustomers(api, q || undefined, cursor));
  const [picked, setPicked] = useState<Json | null>(null);
  const [id, open, close] = useDetailParam('customer', '/customers', false);
  const current = !id ? null : str(picked?.id) === id ? picked : (pages.rows.find((c) => str(c.id) === id) ?? null);
  if (current) return <CustomerDetail c={current} onBack={close} />;
  return (
    <Screen>
      <Field
        value={typed}
        onChangeText={setTyped}
        placeholder={t('cCustomerSearch')}
        accessibilityLabel={t('cCustomerSearch')}
        returnKeyType="search"
        onSubmitEditing={() => setQ(typed.trim())}
      />
      <Loaded query={pages}>
        {() =>
          pages.rows.length === 0 ? (
            // Nothing searched yet: no customers at all, not "no results".
            <EmptyState message={t(q ? 'cNoResults' : 'cNoCustomers')} />
          ) : (
            <Card>
              {pages.rows.map((c) => (
                <ListRow
                  inset={0}
                  key={str(c.id)}
                  title={str(c.name) || t('nameNone')}
                  subtitle={customerSubtitle(t, c, lang)}
                  leading={<Initial name={str(c.name)} />}
                  onPress={() => {
                    setPicked(c);
                    open(str(c.id));
                  }}
                  trailing={
                    <Txt variant="small" color={light.inkMuted} numberOfLines={1}>
                      {t('cBookingsCount', { n: Number(c.bookings ?? 0) })}
                    </Txt>
                  }
                />
              ))}
              <MoreButton pages={pages} />
            </Card>
          )
        }
      </Loaded>
    </Screen>
  );
}

/** "희망 11월 25일" until the visit is fixed by a payment, then the day. */
export function bookingDay(t: T, b: Pick<Booking, 'visit_date' | 'status'>, lang: 'ko' | 'en'): string {
  const day = dateLabel(b.visit_date, lang).replace(/ \(.+\)$/, '');
  return b.status === 0 ? t('v9Wished', { day }) : day;
}

/** x01a: the customer's facts and every booking they made, newest first. */
function CustomerDetail({ c, onBack }: { c: Json; onBack: () => void }) {
  const { t, lang, won, service } = useT();
  const phone = phoneDigits(str(c.phone));
  const bookings = useAdmin(['customer-bookings', phone], (api) => adminBookings(api, { q: phone, limit: 100 }));
  const joined =
    typeof c.created_at === 'string'
      ? new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', {
          dateStyle: 'long',
          timeZone: 'Asia/Seoul',
        }).format(new Date(c.created_at))
      : '-';
  return (
    <Screen max={980}>
      <View style={s.head}>
        <TextButton label={`‹ ${t('back')}`} onPress={onBack} />
        <Txt variant="title" accessibilityRole="header">
          {str(c.name) || t('nameNone')}
        </Txt>
        <Txt variant="small" color={light.inkMuted}>
          {t('v9CustomerDetail')}
        </Txt>
      </View>
      <View style={s.kv}>
        <View style={s.kvRow}>
          <Txt style={s.kvLabel} color={light.inkSoft}>
            {t('v9Phone')}
          </Txt>
          <Txt>{formatKoreanPhone(str(c.phone)) || '-'}</Txt>
        </View>
        <View style={s.kvRow}>
          <Txt style={s.kvLabel} color={light.inkSoft}>
            {t('cJoined')}
          </Txt>
          <Txt>{joined}</Txt>
        </View>
      </View>
      <Loaded query={bookings}>
        {(page) => (
          <>
            <Txt variant="titleSmall" weight="700">
              {t('v9BookingsN', { n: page.items.length })}
            </Txt>
            <Table>
              <Tr head>
                <Td head flex={2}>
                  {t('v9ColBooking')}
                </Td>
                <Td head>{t('v9ColDate')}</Td>
                <Td head>{t('v9ColAmount')}</Td>
                <Td head width={96} end>
                  {t('v9ColStatus')}
                </Td>
              </Tr>
              {page.items.map((b) => {
                const stage = v1Stage(b);
                const price = b.final_price ?? b.estimate;
                return (
                  <Tr
                    key={b.id}
                    label={b.number}
                    onPress={() => router.push(`/schedule?booking=${encodeURIComponent(b.id)}`)}
                  >
                    <Td flex={2}>
                      <View style={s.svc}>
                        <Icon id={`svc_${b.service_code}`} size={28} />
                        <Txt style={s.cell}>{`${b.number} · ${service(b.service_code)}`}</Txt>
                      </View>
                    </Td>
                    <Td muted={b.status === 0}>{bookingDay(t, b, lang)}</Td>
                    <Td muted={b.final_price == null}>
                      {price == null
                        ? '-'
                        : b.final_price == null
                          ? t('v9Estimated', { amount: won(price) })
                          : won(price)}
                    </Td>
                    <Td width={96} end>
                      <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />
                    </Td>
                  </Tr>
                );
              })}
            </Table>
          </>
        )}
      </Loaded>
    </Screen>
  );
}

/** First letter of the name in a grey circle (design v1.9: no decorative tint); a dot when there is no name. */
function Initial({ name }: { name: string }) {
  return (
    <View style={s.initial} accessible={false}>
      <Txt variant="label" color={light.inkSoft}>
        {name.trim().charAt(0) || '·'}
      </Txt>
    </View>
  );
}

const s = StyleSheet.create({
  initial: {
    width: 36,
    height: 36,
    borderRadius: 18,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: light.surfaceHigh,
  },
  head: { flexDirection: 'row', alignItems: 'center', gap: 14, flexWrap: 'wrap' },
  kv: { gap: space.md, paddingBottom: space.lg, borderBottomWidth: 1, borderBottomColor: light.line },
  kvRow: { flexDirection: 'row', gap: space.sm },
  kvLabel: { width: 120 },
  svc: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  cell: { fontSize: 14, lineHeight: 20, flexShrink: 1 },
});

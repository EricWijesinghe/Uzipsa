// 고객: search by name or phone, paged. Points are off in V1, so a row opens nothing.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminCustomers, type Json } from '@uzipsa/api';
import { dateLabel, formatKoreanPhone } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { EmptyState, Field, ListRow, Txt, light } from '@uzipsa/ui';

import { Card, Loaded, MoreButton, Screen, str, useAdminPages } from '../kit';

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
            <EmptyState message={t('cNoResults')} />
          ) : (
            <Card>
              {pages.rows.map((c) => (
                <ListRow
                  inset={0}
                  key={str(c.id)}
                  title={str(c.name) || t('nameNone')}
                  subtitle={customerSubtitle(t, c, lang)}
                  leading={<Initial name={str(c.name)} />}
                  trailing={
                    <Txt variant="small" color={light.inkMuted}>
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

/** First letter of the name in a tinted circle; a person icon's place when there is no name. */
function Initial({ name }: { name: string }) {
  return (
    <View style={s.initial} accessible={false}>
      <Txt variant="label" color={light.brand}>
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
    backgroundColor: light.primaryTint,
  },
});

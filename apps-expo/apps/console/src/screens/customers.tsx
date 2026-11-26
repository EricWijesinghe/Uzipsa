// 고객: search by name or phone, paged. Points are off in V1, so a row opens nothing.

import { useState } from 'react';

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
                  key={str(c.id)}
                  title={str(c.name) || t('nameNone')}
                  subtitle={customerSubtitle(t, c, lang)}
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

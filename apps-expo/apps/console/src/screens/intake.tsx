// 기재사항 (M2.2): bookings whose customer sent the intake page (newest first) and those with a live link still
// waiting. A row opens the booking detail, where the intake card shows the submission. Off: a notice, no list.

import { useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';

import { intakeList } from '@uzipsa/api';
import { visitLabel } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { FilterChips, ListRow, light, space } from '@uzipsa/ui';

import { Loaded, Muted, str, useAdmin, useDetailOpen, useWide } from '../kit';
import { BookingDetail } from './booking-detail';
import { atLabel } from './intake-card';

type Tab = 'submitted' | 'pending';

export default function IntakeScreen() {
  const { t, service, lang } = useT();
  const wide = useWide();
  const [tab, setTab] = useState<Tab>('submitted');
  const [selected, setSelected] = useState<string | null>(null);
  const list = useAdmin(['intake-list', tab], (api) => intakeList(api, tab));
  useDetailOpen(!wide && selected !== null);
  if (!wide && selected) return <BookingDetail id={selected} onBack={() => setSelected(null)} />;
  const rows = (
    <ScrollView contentContainerStyle={s.body}>
      <FilterChips
        inset={0}
        options={[
          { key: 'submitted' as Tab, label: t('itkSubmittedTab') },
          { key: 'pending' as Tab, label: t('itkPendingTab') },
        ]}
        value={tab}
        onChange={setTab}
      />
      <Loaded query={list}>
        {(d) =>
          !d.enabled ? (
            <Muted>{t('itkOff')}</Muted>
          ) : d.items.length === 0 ? (
            <Muted>{t('itkEmpty')}</Muted>
          ) : (
            <View>
              {d.items.map((r) => (
                <ListRow
                  key={str(r.id)}
                  inset={0}
                  title={`${str(r.number)} · ${service(str(r.service_code))}`}
                  subtitle={[
                    visitLabel(str(r.visit_date), Number(r.start_hour ?? 0), lang),
                    r.submitted_at ? t('itkSubmittedAt', { date: atLabel(str(r.submitted_at), lang) }) : null,
                  ]
                    .filter(Boolean)
                    .join(' · ')}
                  selected={selected === str(r.id)}
                  onPress={() => setSelected(str(r.id))}
                />
              ))}
            </View>
          )
        }
      </Loaded>
    </ScrollView>
  );
  if (!wide) return rows;
  return (
    <View style={s.split}>
      <View style={s.grow}>{rows}</View>
      <View style={s.side}>
        {selected ? <BookingDetail id={selected} onBack={() => setSelected(null)} key={selected} /> : null}
      </View>
    </View>
  );
}

const s = StyleSheet.create({
  body: { padding: space.lg, gap: space.md },
  split: { flex: 1, flexDirection: 'row' },
  grow: { flex: 1 },
  side: { width: 420, borderLeftWidth: 1, borderLeftColor: light.line, backgroundColor: light.surface },
});

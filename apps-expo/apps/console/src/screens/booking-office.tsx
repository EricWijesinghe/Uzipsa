// 사무실 정보 on a booking (feature.phone_orders): brand, inflow source and tags, saved together against the version
// read, and office notes (staff only, append-only, newest first). Shown on every booking, app ones too.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  addBookingNote,
  adminFeatures,
  bookingOffice,
  isApiError,
  officeLists,
  setBookingOffice,
  useApi,
  type BookingOffice,
  type OfficeListItem,
} from '@uzipsa/api';
import { dateLabel } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { FilterChips, SecondaryButton, Txt, light, space } from '@uzipsa/ui';
import { duration, enterStyle, useGlass, usePresence } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Loaded, Muted, str, useAdmin, useRun, useWide } from '../kit';
import { TagChecks } from './phone-orders';

/** Whether the office fields differ from what was read (tag order does not count). */
export function officeChanged(
  read: BookingOffice,
  brand: number | null,
  source: number | null,
  tags: number[],
): boolean {
  const a = [...read.tag_ids].sort((x, y) => x - y).join(',');
  const b = [...tags].sort((x, y) => x - y).join(',');
  return read.brand_id !== brand || read.inflow_source_id !== source || a !== b;
}

export function OfficePanel({ bookingId }: { bookingId: string }) {
  const on = useAdmin(['features'], adminFeatures).data?.features?.phone_orders === true;
  const office = useAdmin(['booking-office', bookingId], (api) => bookingOffice(api, bookingId), on);
  const lists = useAdmin(['office-lists'], officeLists, on);
  const { t } = useT();
  const { reduceMotion } = useGlass();
  const ms = reduceMotion ? duration.reduced : duration.medium;
  const { phase } = usePresence(on, ms);
  if (!on) return null;
  return (
    <View style={enterStyle(phase, { translateY: space.sm }, reduceMotion, ms)}>
      <Card title={t('phnOfficeTitle')}>
        <Loaded query={office}>
          {(o) => (
            <Loaded query={lists}>
              {(l) => (
                <Fields
                  key={bookingId}
                  o={o}
                  brands={l.brands}
                  sources={l.sources}
                  tags={l.tags}
                  bookingId={bookingId}
                />
              )}
            </Loaded>
          )}
        </Loaded>
      </Card>
    </View>
  );
}

/** Single choice: active rows plus the booking's own (perhaps switched-off) row. */
function Choice({
  items,
  value,
  onChange,
}: {
  items: OfficeListItem[];
  value: number | null;
  onChange: (v: number | null) => void;
}) {
  const { t } = useT();
  const wide = useWide();
  const options = [
    { key: '', label: t('phnNone') },
    ...items.filter((i) => i.active || i.id === value).map((i) => ({ key: String(i.id), label: i.name })),
  ];
  return (
    <FilterChips
      inset={0}
      wrap={wide}
      options={options}
      value={value === null ? '' : String(value)}
      onChange={(k) => onChange(k ? Number(k) : null)}
    />
  );
}

function Fields({
  o,
  brands,
  sources,
  tags,
  bookingId,
}: {
  o: BookingOffice;
  brands: OfficeListItem[];
  sources: OfficeListItem[];
  tags: OfficeListItem[];
  bookingId: string;
}) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [brand, setBrand] = useState(o.brand_id);
  const [source, setSource] = useState(o.inflow_source_id);
  const [chosen, setChosen] = useState(o.tag_ids);
  const [note, setNote] = useState('');
  // A save raises the version: take the stored choices then, without remounting (a half-typed note stays).
  const [seen, setSeen] = useState(o.version);
  if (seen !== o.version) {
    setSeen(o.version);
    setBrand(o.brand_id);
    setSource(o.inflow_source_id);
    setChosen(o.tag_ids);
  }
  const save = () =>
    void run(
      () =>
        setBookingOffice(api, bookingId, {
          brand_id: brand,
          inflow_source_id: source,
          tag_ids: chosen,
          version: o.version,
        }),
      {
        done: 'cSaved',
        failure: (e) => (isApiError(e, 'booking_changed') ? t('phnChanged') : null),
      },
    );
  const addNote = async () => {
    if (note.trim() === '') return;
    if ((await run(() => addBookingNote(api, bookingId, note.trim()), { done: 'cSaved' })) !== undefined) setNote('');
  };
  return (
    <View style={s.stack}>
      {o.channel === 'phone' ? <Muted>{t('phnChannelPhone')}</Muted> : null}
      <Txt variant="label" color={light.inkSoft}>
        {t('phnBrand')}
      </Txt>
      <Choice items={brands} value={brand} onChange={setBrand} />
      <Txt variant="label" color={light.inkSoft}>
        {t('phnSource')}
      </Txt>
      <Choice items={sources} value={source} onChange={setSource} />
      <TagChecks items={tags} value={chosen} onChange={setChosen} />
      <View style={s.end}>
        <SecondaryButton label={t('save')} onPress={save} disabled={busy || !officeChanged(o, brand, source, chosen)} />
      </View>
      <Txt variant="label" color={light.inkSoft}>
        {t('phnNotes')}
      </Txt>
      <LabeledField label={t('phnNoteAdd')} value={note} onChangeText={setNote} multiline maxLength={2000} />
      <View style={s.end}>
        <SecondaryButton
          label={t('phnNoteAddButton')}
          onPress={() => void addNote()}
          disabled={busy || note.trim() === ''}
        />
      </View>
      {o.notes.length === 0 ? <Muted>{t('phnNotesEmpty')}</Muted> : null}
      {o.notes.map((n) => (
        <View key={n.id} style={s.note}>
          <Txt>{n.body}</Txt>
          <Muted>{[str(n.staff_name), dateLabel(n.created_at.slice(0, 10), lang)].filter(Boolean).join(' · ')}</Muted>
        </View>
      ))}
    </View>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.sm },
  end: { alignSelf: 'flex-end' },
  note: {
    gap: space.xs,
    paddingVertical: space.xs,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: light.line,
  },
});

// Customer app 3.1 on the booking screen (M6.2), each behind its own server switch in GET /v1/features, off by default:
// the office's intake form with the PIPA and contract consent, and the team's progress with the completion photos.

import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  myBookingIntake,
  bookingTimeline,
  getFeatures,
  isApiError,
  submitMyBookingIntake,
  useApi,
  type Json,
} from '@uzipsa/api';
import { seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { CheckRow, Field, FilterChips, InfoRow, SecondaryButton, Txt, light, radii, space, useToast } from '@uzipsa/ui';

import { momentLabel } from './flow';
import { Section } from './screen';

const HOUSE = ['new', 'old', 'occupied'] as const;
const SLOTS = ['morning', 'afternoon', 'between', 'any'] as const;
const TEXT_MAX = 300;

export function useFeatures() {
  const api = useApi();
  return useQuery({ queryKey: ['features'], queryFn: () => getFeatures(api) }).data ?? {};
}

/** A 404 (no live link, switch off) shows nothing; the query never retries it. */
const quiet404 = (count: number, e: unknown) => !(isApiError(e) && e.status === 404) && count < 2;

/** 진행 상황: the steps reached with their time, then the before/after photos the team shared at completion. */
export function BookingTimeline({ bookingId }: { bookingId: string }) {
  const { t, lang } = useT();
  const api = useApi();
  const on = useFeatures().booking_timeline === true;
  const q = useQuery({
    queryKey: ['booking-timeline', bookingId],
    queryFn: () => bookingTimeline(api, bookingId),
    enabled: on,
    retry: quiet404,
  });
  if (!on || !q.data) return null;
  const photos = (key: 'before' | 'after', label: MessageKey) =>
    q.data.photos?.[key]?.length ? (
      <View style={s.photoBlock}>
        <Txt variant="small" color={light.inkMuted}>
          {t(label)}
        </Txt>
        <View style={s.photos}>
          {q.data.photos[key]?.map((url) => (
            <Image key={url} source={{ uri: url }} style={s.photo} contentFit="cover" accessibilityLabel={t(label)} />
          ))}
        </View>
      </View>
    ) : null;
  return (
    <View style={s.gutter}>
      <Section title={t('cxTimelineTitle')}>
        {q.data.steps.length === 0 ? (
          <Txt variant="small" color={light.inkMuted}>
            {t('cxTimelineEmpty')}
          </Txt>
        ) : (
          q.data.steps.map((st) => (
            <InfoRow key={st.step} label={t(`cxStep_${st.step}` as MessageKey)} value={momentLabel(st.at, lang)} />
          ))
        )}
        {photos('before', 'cxPhotosBefore')}
        {photos('after', 'cxPhotosAfter')}
      </Section>
    </View>
  );
}

const str = (v: unknown) => (typeof v === 'string' ? v : '');

/**
 * 기재사항 inside the booking: shown only while the office's intake link is out. The same fields as the link page
 * (website/intake.html) and the same consent; read-only once the team is assigned.
 * shortcut: the road is typed (no 도로명주소 search) and the preferred date is kept, not edited; add searchAddress and a date row if the office asks.
 */
export function BookingIntake({ bookingId }: { bookingId: string }) {
  const { t } = useT();
  const api = useApi();
  const on = useFeatures().app_intake === true;
  const q = useQuery({
    queryKey: ['booking-intake', bookingId],
    queryFn: () => myBookingIntake(api, bookingId),
    enabled: on,
    retry: quiet404,
  });
  if (!on || !q.data) return null;
  return (
    <View style={s.gutter}>
      <Section title={t('cxIntakeTitle')}>
        {q.data.editable === true ? (
          <IntakeForm bookingId={bookingId} view={q.data} />
        ) : (
          <Txt variant="small" color={light.inkMuted}>
            {t('cxIntakeReadOnly')}
          </Txt>
        )}
      </Section>
    </View>
  );
}

function IntakeForm({ bookingId, view }: { bookingId: string; view: Json }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const address = (view.address ?? {}) as Json;
  const contract = view.contract as { id: number; title: string; image_url?: string | null } | null;
  const [f, setF] = useState(() => ({
    road: str(address.road_address),
    detail: str(address.detail),
    area: typeof view.area_pyeong === 'number' ? String(view.area_pyeong) : '',
    house: str(view.house_state),
    slot: str(view.time_slot),
    depositor: str(view.depositor_name),
    parking: str(view.parking),
    request: str(view.request),
    entry: '',
  }));
  const [pipa, setPipa] = useState(false);
  const [agreed, setAgreed] = useState(false);
  const [busy, setBusy] = useState(false);
  const set = (key: keyof typeof f) => (v: string) => setF((o) => ({ ...o, [key]: v }));
  const field = (key: keyof typeof f, label: MessageKey, extra: object = {}) => (
    <Field
      value={f[key]}
      onChangeText={set(key)}
      placeholder={t(label)}
      accessibilityLabel={t(label)}
      maxLength={TEXT_MAX}
      {...extra}
    />
  );
  const save = async () => {
    setBusy(true);
    try {
      const area = Number(f.area.replace(',', '.'));
      await submitMyBookingIntake(api, bookingId, {
        road_address: f.road.trim(),
        detail: f.detail.trim(),
        ...(f.area.trim() && Number.isFinite(area) ? { area_pyeong: area } : {}),
        ...(f.house ? { house_state: f.house } : {}),
        ...(f.slot ? { time_slot: f.slot } : {}),
        depositor_name: f.depositor.trim(),
        parking: f.parking.trim(),
        request: f.request.trim(),
        ...(f.entry ? { entry_code: f.entry } : {}), // blank keeps the stored code
        // The server replaces the stored answers, so a still-valid preferred date (set on the link page) goes back unchanged.
        ...(str(view.preferred_date) >= seoulDate() ? { preferred_date: view.preferred_date } : {}),
        pipa_version: view.pipa_version,
        pipa_agreed: pipa,
        ...(contract ? { contract_id: contract.id, contract_agreed: agreed } : {}),
      });
      void queryClient.invalidateQueries({ queryKey: ['booking-intake', bookingId] });
      toast(t('cxIntakeSaved'));
    } catch (e) {
      if (isApiError(e, 'contract_changed'))
        void queryClient.invalidateQueries({ queryKey: ['booking-intake', bookingId] });
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <>
      <Txt variant="small" color={light.inkMuted}>
        {t('cxIntakeHint')}
      </Txt>
      {field('road', 'cxRoad')}
      {field('detail', 'cxDetail')}
      {field('area', 'cxArea', { keyboardType: 'decimal-pad' })}
      <Txt variant="label">{t('itkHouse')}</Txt>
      <FilterChips
        options={HOUSE.map((k) => ({ key: k, label: t(`itkHouse_${k}` as MessageKey) }))}
        value={f.house as (typeof HOUSE)[number]}
        onChange={set('house')}
        inset={0}
        wrap
      />
      <Txt variant="label">{t('itkSlot')}</Txt>
      <FilterChips
        options={SLOTS.map((k) => ({ key: k, label: t(`itkSlot_${k}` as MessageKey) }))}
        value={f.slot as (typeof SLOTS)[number]}
        onChange={set('slot')}
        inset={0}
        wrap
      />
      {field('depositor', 'itkDepositor')}
      {field('parking', 'cxParking')}
      {field('request', 'cxRequest', { multiline: true })}
      {field('entry', 'itkEntry', { secureTextEntry: true, autoComplete: 'off' })}
      <Txt variant="small" color={light.inkMuted}>
        {view.entry_code_set === true ? t('itkEntrySet') : t('cxEntryNote')}
      </Txt>
      <View style={s.notice}>
        <Txt weight="700">{t('cxPipaTitle')}</Txt>
        <Txt variant="small">{t('cxPipaBody')}</Txt>
      </View>
      <CheckRow label={t('cxPipaAgree')} checked={pipa} onChange={setPipa} />
      {contract ? (
        <View style={s.notice}>
          <Txt weight="700">{`${t('cxContract')} · ${contract.title}`}</Txt>
          {contract.image_url ? (
            <Image
              source={{ uri: contract.image_url }}
              style={s.contract}
              contentFit="contain"
              accessibilityLabel={contract.title}
            />
          ) : null}
        </View>
      ) : null}
      {contract ? <CheckRow label={t('cxContractAgree')} checked={agreed} onChange={setAgreed} /> : null}
      <SecondaryButton
        label={t('save')}
        onPress={() => void save()}
        disabled={busy || !pipa || (contract != null && !agreed) || !f.road.trim()}
      />
    </>
  );
}

const PHOTO = 88;
const CONTRACT_H = 360;

const s = StyleSheet.create({
  // The booking screen lays these out edge to edge: they keep the 20 px gutter every other section has.
  gutter: { paddingHorizontal: space.gutter },
  photoBlock: { gap: space.xs },
  photos: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  photo: { width: PHOTO, height: PHOTO, borderRadius: radii.card },
  notice: { borderWidth: 1, borderColor: light.line, borderRadius: radii.card, padding: space.lg, gap: space.sm },
  contract: { width: '100%', height: CONTRACT_H },
});

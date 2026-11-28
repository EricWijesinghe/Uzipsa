import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';

import { estimateQuote, listAddresses, queryKeys, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { FilterChips, InfoRow, ListRow, PrimaryButton, Txt, light, useToast } from '@uzipsa/ui';

import { useServices } from '../../src/api';
import { setDraft, updateDraft } from '../../src/draft';
import { addressStep } from '../../src/flow';
import {
  answersBody,
  BUILDINGS,
  BUILDING_KEYS,
  cleaningTypes,
  estimateTotal,
  initialAnswers,
  isHome,
  LAYOUT_KEYS,
  layoutsFor,
  LUGGAGE,
  luggageKey,
  MAX_ROOM_COUNT,
  stepDone,
  stepsFor,
  TYPE_KEYS,
  type Answers,
} from '../../src/quote';
import { Screen, Section } from '../../src/screen';
import { requireSignIn } from '../../src/sign-in';

const COUNTS = Array.from({ length: MAX_ROOM_COUNT + 1 }, (_, n) => String(n));

/** 입주/이사/집 전체 "질문으로 계산": the estimate questions, then the address and the wished day like every service. */
export default function QuoteFlow() {
  const { code, home: homeParam } = useLocalSearchParams<{ code: string; home?: string }>();
  const home = isHome(homeParam) ? homeParam : null;
  const { t, won, serviceDesc, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const service = useServices().data?.find((s) => s.code === code);
  const steps = stepsFor(code);
  const [index, setIndex] = useState(0);
  const [a, setA] = useState<Answers>(() => initialAnswers(code, home));
  const [busy, setBusy] = useState(false);
  const step = steps[index] ?? 'space';
  const last = index === steps.length - 1;
  const set = (patch: Partial<Answers>) => setA((prev) => ({ ...prev, ...patch }));
  const complete = steps.every((s) => stepDone(s, a));
  const body = { ...answersBody(a), service_code: code };
  const estimate = useQuery({
    queryKey: ['quote-estimate', body],
    enabled: complete,
    queryFn: () => estimateQuote(api, body),
  });
  const total = estimateTotal(estimate.data);

  const finish = async () => {
    if (!service) return;
    setDraft({
      service: code,
      quote: true,
      needsPrep: false,
      unitIndex: null,
      answers: answersBody(a),
      estimate: total,
    });
    if (!(await requireSignIn(router, api.session, 'quote'))) return;
    setBusy(true);
    try {
      const addresses = await queryClient.fetchQuery({
        queryKey: queryKeys.addresses,
        queryFn: () => listAddresses(api),
      });
      const next = addressStep(addresses, service);
      if (next.next === 'schedule') updateDraft({ addressId: next.addressId });
      router.push(next.next === 'schedule' ? '/book/schedule' : '/book/address');
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  const yesNo = (value: boolean | null, onPick: (v: boolean) => void) => (
    <FilterChips
      options={[
        { key: 'yes', label: t('dfHas') },
        { key: 'no', label: t('dfNone') },
      ]}
      value={value === null ? ('' as 'yes') : value ? 'yes' : 'no'}
      onChange={(k) => onPick(k === 'yes')}
    />
  );

  return (
    <Screen
      title={`${index + 1}/${steps.length}`}
      onBack={index > 0 ? () => setIndex(index - 1) : undefined}
      footer={
        <PrimaryButton
          label={t('next')}
          disabled={!stepDone(step, a) || !service}
          busy={busy}
          onPress={() => (last ? void finish() : setIndex(index + 1))}
        />
      }
    >
      {step === 'type' ? (
        <>
          <Txt variant="headline">{t('quoteTypeTitle')}</Txt>
          {serviceDesc(code) ? <Txt color={light.inkSoft}>{serviceDesc(code)}</Txt> : null}
          <Section>
            {cleaningTypes(code).map((c) => (
              <ListRow
                key={c}
                title={t(TYPE_KEYS[c] ?? 'quoteUnknown')}
                selected={a.cleaning_type === c}
                onPress={() => set({ cleaning_type: c })}
              />
            ))}
          </Section>
          <Section title={t('luggageTitle')}>
            {LUGGAGE.map((l) => (
              <ListRow
                key={l}
                title={t(luggageKey(l, code === 'move_out'))}
                selected={a.luggage === l}
                onPress={() => set({ luggage: l })}
              />
            ))}
          </Section>
        </>
      ) : null}

      {step === 'basic' ? (
        <>
          <Txt variant="headline">{t('quoteBasicTitle')}</Txt>
          <Txt variant="small" color={light.inkMuted}>
            {t('dfBasicBody')}
          </Txt>
          {home ? null : (
            <Section title={t('buildingType')}>
              {BUILDINGS.map((b) => (
                <ListRow
                  key={b}
                  title={t(BUILDING_KEYS[b] ?? 'quoteUnknown')}
                  selected={a.building === b}
                  onPress={() => set({ building: b })}
                />
              ))}
            </Section>
          )}
          <Section title={t('layoutTitle')}>
            {layoutsFor(home).map((l) => (
              <ListRow
                key={l}
                title={t(LAYOUT_KEYS[l] ?? 'quoteUnknown')}
                selected={a.layout === l}
                onPress={() => set({ layout: l })}
              />
            ))}
          </Section>
          <Section title={t('dfDuplexTitle')}>{yesNo(a.duplex, (v) => set({ duplex: v }))}</Section>
        </>
      ) : null}

      {step === 'space' ? (
        <>
          <Txt variant="headline">{t('quoteSpaceTitle')}</Txt>
          <Section title={t('dfBathCount')}>
            <FilterChips
              options={COUNTS.map((n) => ({ key: n, label: n }))}
              value={String(a.bathrooms)}
              onChange={(n) => set({ bathrooms: Number(n) })}
            />
          </Section>
          <Section title={t('dfBalconyCount')}>
            <FilterChips
              options={COUNTS.map((n) => ({ key: n, label: n }))}
              value={String(a.balconies)}
              onChange={(n) => set({ balconies: Number(n) })}
            />
          </Section>
          <Section title={t('dfElevatorTitle')}>{yesNo(a.elevator, (v) => set({ elevator: v }))}</Section>
          {a.elevator === false ? (
            <Section title={t('hgFloorTitle')}>
              <ListRow
                title={t('hgFloorLow')}
                selected={!a.floor_3_or_higher}
                onPress={() => set({ floor_3_or_higher: false })}
              />
              <ListRow
                title={t('hgFloorHigh')}
                selected={a.floor_3_or_higher}
                onPress={() => set({ floor_3_or_higher: true })}
              />
            </Section>
          ) : null}
          {total !== null ? (
            <Section>
              <InfoRow label={t('dfEstAmount')} value={won(total)} strong />
              <Txt variant="small" color={light.inkMuted}>
                {t('hgEstimateNote')}
              </Txt>
            </Section>
          ) : null}
        </>
      ) : null}
    </Screen>
  );
}

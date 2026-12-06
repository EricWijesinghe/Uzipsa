import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useState, type ReactNode } from 'react';
import { ActivityIndicator, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { estimateQuote, listAddresses, queryKeys, useApi } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';

import { useServices } from '../../src/api';
import { RadioRow } from '../../src/design-rows';
import { setDraft, updateDraft } from '../../src/draft';
import { addressStep } from '../../src/flow';
import { BackHeader } from '../../src/header';
import {
  answersBody,
  cleaningTypes,
  estimateTotal,
  initialAnswers,
  isHome,
  LAYOUT_KEYS,
  layoutsFor,
  luggageFor,
  luggageKey,
  MAX_ROOM_COUNT,
  quoteSteps,
  stepDone,
  TYPE_KEYS,
  type Answers,
} from '../../src/quote';
import { requireSignIn } from '../../src/sign-in';

const BATHS = Array.from({ length: MAX_ROOM_COUNT }, (_, n) => String(n + 1));
const BALCONIES = Array.from({ length: MAX_ROOM_COUNT + 1 }, (_, n) => String(n));

/**
 * 입주/이사/집 전체 "질문으로 계산" (c07m1–m4, c07h1, c07j1): three question pages, the estimate with the answers,
 * then the address and the wished day like every service.
 */
export default function QuoteFlow() {
  const { code, home: homeParam } = useLocalSearchParams<{ code: string; home?: string }>();
  const home = isHome(homeParam) ? homeParam : null;
  const { t, won, service: serviceName, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const queryClient = useQueryClient();
  const service = useServices().data?.find((s) => s.code === code);
  const [index, setIndex] = useState(0);
  const [a, setA] = useState<Answers>(() => initialAnswers(code, home));
  const [busy, setBusy] = useState(false);
  const steps = quoteSteps(code);
  const pages = steps.length - 1;
  const step = steps[index] ?? 'estimate';
  const set = (patch: Partial<Answers>) => setA((prev) => ({ ...prev, ...patch }));
  const complete = steps.every((s) => stepDone(s, a));
  const body = { ...answersBody(a), service_code: code };
  const estimate = useQuery({
    queryKey: ['quote-estimate', body],
    enabled: complete,
    queryFn: () => estimateQuote(api, body),
  });
  const total = estimateTotal(estimate.data);
  const wholeHome = code === 'whole_home';
  const moveOut = code === 'move_out';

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

  const chips = (options: { key: string; label: string }[], value: string, onPick: (k: string) => void) => (
    <FilterChips options={options} value={value} onChange={onPick} inset={0} wrap />
  );
  const yesNo = (value: boolean | null, yes: string, no: string, onPick: (v: boolean) => void, noFirst = false) => {
    const options = [
      { key: 'yes', label: yes },
      { key: 'no', label: no },
    ];
    return chips(noFirst ? options.reverse() : options, value === null ? '' : value ? 'yes' : 'no', (k) =>
      onPick(k === 'yes'),
    );
  };
  const luggage = (
    <>
      {luggageFor(code).map((l) => (
        <RadioRow
          key={l}
          title={t(luggageKey(l, moveOut))}
          selected={a.luggage === l}
          onPress={() => set({ luggage: l })}
        />
      ))}
    </>
  );
  const footerLabel =
    step === 'estimate' ? t('consultAskButton') : step === 'space' ? t('quoteSeeEstimate') : t('next');

  return (
    <SafeAreaView style={s.screen}>
      <BackHeader
        title={serviceName(code)}
        onBack={index > 0 ? () => setIndex(index - 1) : undefined}
        right={
          index < pages ? (
            <Txt variant="small" color={light.inkMuted} style={s.counter}>
              {`${index + 1} / ${pages}`}
            </Txt>
          ) : null
        }
      />
      <ScrollView contentContainerStyle={s.body}>
        {step === 'type' && wholeHome ? (
          <>
            <Head title={t('luggageTitle')} body={t('quoteWholeHomeType')} />
            <View accessibilityRole="radiogroup">{luggage}</View>
          </>
        ) : null}

        {step === 'type' && !wholeHome ? (
          <>
            <Head title={t('quoteTypeTitle')} />
            <View accessibilityRole="radiogroup">
              {cleaningTypes(code).map((c) => (
                <RadioRow
                  key={c}
                  title={t(TYPE_KEYS[c] ?? 'quoteUnknown')}
                  selected={a.cleaning_type === c}
                  onPress={() => set({ cleaning_type: c })}
                />
              ))}
            </View>
            <Group title={t('luggageTitle')} rows>
              {luggage}
            </Group>
          </>
        ) : null}

        {step === 'basic' ? (
          <>
            <Head title={t('quoteBasicTitle')} body={t('quoteBasicBody')} />
            <Group title={t('layoutTitle')} rows>
              {layoutsFor(home).map((l) => (
                <RadioRow
                  key={l}
                  title={t(LAYOUT_KEYS[l] ?? 'quoteUnknown')}
                  selected={a.layout === l}
                  onPress={() => set({ layout: l })}
                />
              ))}
            </Group>
            <Group title={t('duplexTitle')}>
              {yesNo(a.duplex, t('quoteYes'), t('no'), (v) => set({ duplex: v }), true)}
            </Group>
          </>
        ) : null}

        {step === 'space' ? (
          <>
            <Head title={t('quoteSpaceTitle')} />
            <Group title={t('dfBathCount')}>
              {chips(
                BATHS.map((n) => ({ key: n, label: n })),
                String(a.bathrooms),
                (n) => set({ bathrooms: Number(n) }),
              )}
            </Group>
            <Group title={t('dfBalconyCount')}>
              {chips(
                BALCONIES.map((n) => ({ key: n, label: n })),
                String(a.balconies),
                (n) => set({ balconies: Number(n) }),
              )}
            </Group>
            <Group title={t('elevatorTitle')}>
              {yesNo(a.elevator, t('dfHas'), t('dfNone'), (v) => set({ elevator: v }))}
            </Group>
            {a.elevator === false ? (
              <Group title={t('hgFloorTitle')}>
                {yesNo(
                  a.floor_3_or_higher,
                  t('hgFloorHigh'),
                  t('hgFloorLow'),
                  (v) => set({ floor_3_or_higher: v }),
                  true,
                )}
              </Group>
            ) : null}
          </>
        ) : null}

        {step === 'estimate' ? (
          <>
            <Head title={t('quoteEstimateTitle')} body={t('quoteEstimateBody')} />
            <View style={s.amount} accessibilityLiveRegion="polite">
              <Txt variant="label" weight="400" color={light.inkMuted}>
                {t('estimate')}
              </Txt>
              {total !== null ? (
                <Txt variant="amount">{won(total)}</Txt>
              ) : estimate.isError ? (
                <Txt color={light.danger}>{error(estimate.error)}</Txt>
              ) : (
                <ActivityIndicator color={light.brand} style={s.spinner} />
              )}
            </View>
            <View style={s.kv}>
              <Pair label={t('quoteSumType')}>
                {`${t(TYPE_KEYS[a.cleaning_type ?? ''] ?? 'quoteUnknown')} · ${t(luggageKey(a.luggage, moveOut))}`}
              </Pair>
              <Pair label={t('layoutTitle')}>
                {`${t(LAYOUT_KEYS[a.layout ?? ''] ?? 'quoteUnknown')} · ${t(a.duplex ? 'quoteDuplexYes' : 'quoteDuplexNo')}`}
              </Pair>
              <Pair label={t('quoteSumSpace')}>
                {t('quoteSpaceLine', {
                  bath: a.bathrooms,
                  balcony: a.balconies,
                  elevator: t(a.elevator ? 'dfHas' : 'dfNone'),
                })}
              </Pair>
            </View>
            <View style={s.change}>
              <TextButton label={t('quoteChangeAnswers')} onPress={() => setIndex(0)} />
            </View>
          </>
        ) : null}
      </ScrollView>
      <View style={s.footer}>
        <PrimaryButton
          label={footerLabel}
          disabled={!stepDone(step, a) || !service}
          busy={busy}
          onPress={() => (step === 'estimate' ? void finish() : setIndex(index + 1))}
        />
      </View>
    </SafeAreaView>
  );
}

function Head({ title, body }: { title: string; body?: string }) {
  return (
    <View style={s.head}>
      <Txt variant="headline" accessibilityRole="header">
        {title}
      </Txt>
      {body ? (
        <Txt variant="small" color={light.inkSoft}>
          {body}
        </Txt>
      ) : null}
    </View>
  );
}

/** A titled question: radio rows sit right under the title, chips get the 8 gap. */
function Group({ title, rows = false, children }: { title: string; rows?: boolean; children: ReactNode }) {
  return (
    <View style={rows ? null : s.group}>
      <Txt variant="titleSmall" weight="700" style={rows ? s.rowsTitle : null} accessibilityRole="header">
        {title}
      </Txt>
      <View accessibilityRole={rows ? 'radiogroup' : undefined}>{children}</View>
    </View>
  );
}

function Pair({ label, children }: { label: string; children: string }) {
  return (
    <View style={s.pair}>
      <Txt variant="small" color={light.inkMuted} style={s.pairLabel}>
        {label}
      </Txt>
      <Txt style={s.pairValue}>{children}</Txt>
    </View>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  counter: { paddingRight: space.md },
  body: { paddingHorizontal: space.gutter, paddingTop: space.xs, paddingBottom: space.huge, gap: space.xxl },
  head: { gap: 6 },
  group: { gap: space.sm },
  rowsTitle: { paddingBottom: space.xs },
  amount: {
    gap: space.xs,
    borderTopWidth: 1,
    borderBottomWidth: 1,
    borderColor: light.line,
    paddingVertical: space.lg,
  },
  spinner: { alignSelf: 'flex-start' },
  kv: { gap: space.sm },
  pair: { flexDirection: 'row', gap: space.md },
  pairLabel: { width: 88, lineHeight: 22 },
  pairValue: { flex: 1 },
  change: { alignSelf: 'flex-start', marginLeft: -space.sm },
  footer: { padding: space.gutter, backgroundColor: light.surface },
});

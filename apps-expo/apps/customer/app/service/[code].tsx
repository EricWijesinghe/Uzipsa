import { useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { listAddresses, queryKeys, useApi } from '@uzipsa/api';
import { countCap, listMinutes, listPrice, serviceIcon, type Service } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { CheckRow, EmptyState, Icon, MIN_TOUCH, PrimaryButton, Txt, light, radii, space, useToast } from '@uzipsa/ui';
import { flowName } from '@uzipsa/ui/src/glass';

import { useServices } from '../../src/api';
import { CheckList, NoteLines, NumberedSteps, RadioRow } from '../../src/design-rows';
import { setDraft, updateDraft } from '../../src/draft';
import { addressStep, serviceRoute } from '../../src/flow';
import { BackHeader } from '../../src/header';
import { useConsultFirst } from '../../src/gates';
import { asksMoveType } from '../../src/quote';
import { Loading } from '../../src/screen';
import { requireSignIn } from '../../src/sign-in';

/**
 * Service detail (c07, c07a–j, c07m): the art beside the title, then by price kind the 예상 금액 and time (fixed), the
 * options with the estimate in a bottom bar (unit, counts), or the three question steps (quote). Pay-now (consult_first
 * off): the price is final and the button books.
 */
export default function ServiceScreen() {
  const { code } = useLocalSearchParams<{ code: string }>();
  const services = useServices();
  const { t, service: serviceName } = useT();
  const service = services.data?.find((sv) => sv.code === code);
  if (service) return <Detail key={service.code} s={service} />;
  // Loading and errors look as on every other screen: the title, then skeleton rows or the error card with retry.
  return (
    <SafeAreaView style={st.screen}>
      <BackHeader title={code ? serviceName(code) : undefined} />
      {services.data === undefined ? (
        <Loading error={services.error} onRetry={() => void services.refetch()} />
      ) : (
        <EmptyState message={t('noContent')} />
      )}
    </SafeAreaView>
  );
}

/** Services whose option line reads "개당 9,000원" (one price per piece) rather than the option's own price. */
const PER_PIECE = new Set(['window', 'mattress']);

function Detail({ s }: { s: Service }) {
  const { t, service, serviceDesc, serviceNotes, unit, duration, won, error } = useT();
  // Pay-now (consult_first off): the shown price is the final price, nothing is settled in a consultation.
  const consult = useConsultFirst();
  const router = useRouter();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [busy, setBusy] = useState(false);
  const units = s.pricing.units ?? [];
  const [unitIndex, setUnitIndex] = useState(0);
  // A single-option counts service (mattress) starts at one, as its unit picker did.
  const [counts, setCounts] = useState<number[]>(() => units.map(() => (units.length === 1 ? 1 : 0)));
  const type = s.pricing.type;
  const choice = { unit: unitIndex, counts };
  const price = listPrice(s, choice);
  const minutes = listMinutes(s, choice);
  const items = counts.reduce((a, b) => a + b, 0);
  const cap = countCap(s);
  const name = service(s.code);
  const priceLabel = t(consult ? 'estimate' : 'dfPriceVat');
  const priceNote = consult ? t('svcPriceNote') : t('vatIncluded');
  const notes = [
    ...(s.max_pyeong ? [t(s.code === 'studio' ? 'svcStudioLimit' : 'svcSizeLimit', { max: s.max_pyeong })] : []),
    ...(s.needs_preparation && type !== 'quote' ? [t('svcTools')] : []),
    ...serviceNotes(s.code),
  ];
  const includes = lines(t, `svcIncludes_${s.code}`);
  const question = lines(t, `svcQuestion_${s.code}`)[0];
  const action = t(consult ? 'consultAskButton' : 'dfBookNow');

  /** Question services go to their questions; the others keep the choice, sign in, then address or wished day. */
  const next = async () => {
    const route = serviceRoute(s);
    if (route) return router.push(route);
    setDraft({
      service: s.code,
      quote: false,
      needsPrep: s.needs_preparation === true,
      unitIndex: type === 'unit' ? unitIndex : null,
      ...(type === 'counts' ? { counts } : {}),
      estimate: price,
    });
    if (!(await requireSignIn(router, api.session, 'book'))) return;
    setBusy(true);
    try {
      const addresses = await queryClient.fetchQuery({
        queryKey: queryKeys.addresses,
        queryFn: () => listAddresses(api),
      });
      const step = addressStep(addresses, s);
      if (step.next === 'schedule') updateDraft({ addressId: step.addressId });
      router.push(step.next === 'schedule' ? '/book/schedule' : '/book/address');
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  const optionLine = (u: { price: number; minutes: number }) => {
    const each = PER_PIECE.has(s.code) ? t('svcEach', { price: won(u.price) }) : won(u.price);
    return units.length === 1 || type === 'unit' ? `${each} · ${t('svcAbout', { time: duration(u.minutes) })}` : each;
  };

  return (
    <SafeAreaView style={st.screen}>
      <BackHeader />
      <ScrollView contentContainerStyle={st.scroll}>
        <View style={st.head}>
          {/* The tapped tile or row grows into this art (web matched geometry, flowTo on home). */}
          <View style={flowName(`svc-${s.code}`)}>
            <Art s={s} label={name} />
          </View>
          <View style={st.headText}>
            <Txt variant="headline">{name}</Txt>
            {serviceDesc(s.code) ? (
              <Txt variant="small" color={light.inkSoft}>
                {serviceDesc(s.code)}
              </Txt>
            ) : null}
          </View>
        </View>

        {type === 'fixed' ? (
          <View>
            <View style={st.facts}>
              <Fact label={priceLabel} value={price === null ? t('v1PriceAfterConsult') : won(price)} />
              <View style={st.factRule} />
              <Fact label={t('dfDuration')} value={t('svcAbout', { time: duration(minutes) })} />
            </View>
            <Txt variant="small" color={light.inkSoft} style={st.factNote}>
              {priceNote}
            </Txt>
          </View>
        ) : null}

        {type === 'quote' ? (
          <View>
            <View style={st.facts}>
              <Fact label={priceLabel} value={t('svcQuoteValue')} />
            </View>
            <Txt variant="small" color={light.inkSoft} style={st.factNote}>
              {t('svcQuoteNote')}
            </Txt>
          </View>
        ) : null}

        {includes.length > 0 ? (
          <View style={st.block}>
            <Txt variant="titleSmall" weight="700" accessibilityRole="header">
              {t('svcIncludesTitle')}
            </Txt>
            <CheckList items={includes} />
          </View>
        ) : null}

        {type === 'quote' ? (
          <View style={st.steps}>
            <Txt variant="titleSmall" weight="700" accessibilityRole="header">
              {t('svcStepsTitle')}
            </Txt>
            <NumberedSteps
              steps={[
                {
                  title: t('svcStep1'),
                  body: t(
                    s.code === 'whole_home'
                      ? 'svcStep1BodyWhole'
                      : asksMoveType(s.code)
                        ? 'svcStep1Body'
                        : 'svcStep1BodyHome',
                  ),
                },
                { title: t('svcStep2'), body: t('svcStep2Body') },
                { title: t('consultAskButton'), body: t('svcStep3Body') },
              ]}
            />
          </View>
        ) : null}
        {type === 'quote' && s.needs_preparation ? (
          <Txt variant="small" color={light.inkSoft}>{`· ${t('svcTools')}`}</Txt>
        ) : null}

        {type === 'unit' ? (
          <View accessibilityRole="radiogroup">
            {question ? <Question text={question} /> : null}
            {units.map((u, i) => (
              <RadioRow
                key={u.label_key}
                title={unit(u.label_key)}
                subtitle={optionLine(u)}
                selected={i === unitIndex}
                onPress={() => setUnitIndex(i)}
              />
            ))}
          </View>
        ) : null}

        {type === 'counts' ? (
          <View>
            {question ? <Question text={question} /> : null}
            {units.map((u, i) => {
              const n = counts[i] ?? 0;
              const set = (v: number) => setCounts((c) => c.map((x, j) => (j === i ? v : x)));
              return cap === 1 ? (
                <View key={u.label_key} style={st.optionRow}>
                  <CheckRow
                    label={unit(u.label_key)}
                    note={optionLine(u)}
                    checked={n > 0}
                    onChange={(on) => set(on ? 1 : 0)}
                  />
                </View>
              ) : (
                <View key={u.label_key} style={[st.optionRow, st.option]}>
                  <View style={st.grow}>
                    <Txt>{unit(u.label_key)}</Txt>
                    <Txt variant="small" color={light.inkMuted}>
                      {optionLine(u)}
                    </Txt>
                  </View>
                  <Stepper value={n} max={cap} label={unit(u.label_key)} onChange={set} />
                </View>
              );
            })}
            {items >= 2 && (s.pricing.multi_discount_bps ?? 0) > 0 ? (
              <Txt weight="700" color={light.brand} style={st.discount}>
                {t('countsDiscount', { percent: Math.floor((s.pricing.multi_discount_bps ?? 0) / 100) })}
              </Txt>
            ) : null}
          </View>
        ) : null}

        {(type === 'unit' || type === 'counts') && notes.length === 0 ? (
          <Txt variant="small" color={light.inkSoft}>
            {priceNote}
          </Txt>
        ) : null}
        <NoteLines title={t('svcNotesTitle')} lines={notes} />
      </ScrollView>

      {type === 'unit' || type === 'counts' ? (
        <View style={st.bar}>
          <View style={st.barAmount}>
            <Txt variant="label" weight="400" color={light.inkMuted}>
              {priceLabel}
            </Txt>
            {/* Nothing picked yet: ask for a choice instead of showing ₩0. */}
            <Txt variant="titleSmall" weight="700">
              {type === 'counts' && items === 0 ? t('svcPickPrompt') : won(price ?? 0)}
            </Txt>
          </View>
          <View style={st.barButton}>
            <PrimaryButton
              label={action}
              onPress={() => void next()}
              disabled={type === 'counts' && items === 0}
              busy={busy}
            />
          </View>
        </View>
      ) : (
        <View style={st.footer}>
          <PrimaryButton
            label={type === 'quote' ? t('svcQuoteStart') : action}
            onPress={() => void next()}
            busy={busy}
          />
        </View>
      )}
    </SafeAreaView>
  );
}

/** Lines of an optional message: a missing key gives none. */
function lines(t: ReturnType<typeof useT>['t'], key: string): string[] {
  const text = t(key as MessageKey);
  if (text === key) return [];
  return text.split('\n').filter((l) => l.trim() !== '');
}

function Question({ text }: { text: string }) {
  return (
    <Txt variant="titleSmall" weight="700" style={st.question} accessibilityRole="header">
      {text}
    </Txt>
  );
}

/** The service art beside the title (88): the console's catalogue photo when set, else the bundled picture. */
function Art({ s, label }: { s: Service; label: string }) {
  const url = s.content?.image_url;
  if (typeof url === 'string' && url.startsWith('https://')) {
    return <Image source={{ uri: url }} style={st.art} contentFit="cover" accessibilityLabel={label} />;
  }
  return <Icon id={serviceIcon(s)} size={ART} label={label} />;
}

function Fact({ label, value }: { label: string; value: string }) {
  return (
    <View style={st.fact}>
      <Txt variant="label" weight="400" color={light.inkMuted}>
        {label}
      </Txt>
      <Txt variant="titleSmall" weight="700">
        {value}
      </Txt>
    </View>
  );
}

function Stepper({
  value,
  max,
  label,
  onChange,
}: {
  value: number;
  max: number;
  label: string;
  onChange: (n: number) => void;
}) {
  const step = (d: number, glyph: string, off: boolean) => (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`${label} ${glyph}`}
      accessibilityState={{ disabled: off }}
      disabled={off}
      onPress={() => onChange(value + d)}
      style={[st.stepBtn, off ? st.stepOff : null]}
    >
      <Txt variant="title" color={light.ink}>
        {glyph}
      </Txt>
    </Pressable>
  );
  return (
    <View style={st.stepper}>
      {step(-1, '−', value <= 0)}
      <Txt weight="700" style={st.stepValue}>
        {value}
      </Txt>
      {step(1, '+', value >= max)}
    </View>
  );
}

const ART = 88;

const st = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  scroll: { paddingHorizontal: space.gutter, paddingBottom: space.huge, gap: space.xl },
  head: { flexDirection: 'row', alignItems: 'center', gap: space.lg },
  headText: { flex: 1, gap: 2 },
  art: { width: ART, height: ART, borderRadius: radii.tile },
  facts: {
    flexDirection: 'row',
    borderTopWidth: 1,
    borderBottomWidth: 1,
    borderColor: light.line,
    paddingVertical: 14,
  },
  fact: { flex: 1, gap: space.xs },
  factRule: { width: 1, alignSelf: 'stretch', backgroundColor: light.line, marginHorizontal: space.lg },
  factNote: { marginTop: space.md },
  block: { gap: space.sm },
  steps: { gap: space.md },
  question: { paddingBottom: space.xs },
  optionRow: { paddingVertical: space.md, borderBottomWidth: 1, borderBottomColor: light.line },
  option: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  grow: { flex: 1 },
  discount: { paddingTop: space.md },
  footer: { padding: space.gutter, backgroundColor: light.surface },
  bar: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.lg,
    paddingHorizontal: space.gutter,
    paddingVertical: space.md,
    borderTopWidth: 1,
    borderTopColor: light.line,
    backgroundColor: light.surface,
  },
  barAmount: { flex: 1, gap: space.xs },
  barButton: { flex: 1.3 },
  stepper: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  stepBtn: {
    width: MIN_TOUCH,
    height: MIN_TOUCH,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    alignItems: 'center',
    justifyContent: 'center',
  },
  stepOff: { opacity: 0.5 },
  stepValue: { minWidth: 24, textAlign: 'center' },
});

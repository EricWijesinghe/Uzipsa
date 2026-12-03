import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { listAddresses, queryKeys, useApi, useSession } from '@uzipsa/api';
import { countCap, listMinutes, listPrice, scopeGroupFor, serviceIcon, type Service } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Icon, ListRow, MIN_TOUCH, PrimaryButton, Txt, light, radii, serviceTint, space, useToast } from '@uzipsa/ui';

import { useServices } from '../../src/api';
import { setDraft, updateDraft } from '../../src/draft';
import { addressStep, serviceRoute } from '../../src/flow';
import { BackHeader } from '../../src/header';
import { useConsultFirst } from '../../src/gates';
import { requireSignIn } from '../../src/sign-in';

/** Service detail (c07). Pay-now: the price is final; with consult_first on it reads 예상 금액, set in the consultation. */
export default function ServiceScreen() {
  const { code } = useLocalSearchParams<{ code: string }>();
  const services = useServices();
  const { t, error } = useT();
  const service = services.data?.find((sv) => sv.code === code);
  if (service) return <Detail key={service.code} s={service} />;
  return (
    <SafeAreaView style={st.screen}>
      <BackHeader />
      <View style={st.gutter}>
        {services.isError ? (
          <>
            <Txt color={light.danger}>{error(services.error)}</Txt>
            <PrimaryButton label={t('retry')} onPress={() => void services.refetch()} />
          </>
        ) : services.isPending ? (
          <ActivityIndicator color={light.brand} />
        ) : (
          <Txt color={light.inkMuted}>{t('noContent')}</Txt>
        )}
      </View>
    </SafeAreaView>
  );
}

/** "ⓘ 서비스 범위" in the header (design p07): what this kind of clean includes. */
function ScopeLink({ code }: { code: string }) {
  const { t } = useT();
  const router = useRouter();
  return (
    <Pressable
      accessibilityRole="link"
      onPress={() => router.push({ pathname: '/scope', params: { group: scopeGroupFor(code) } })}
      style={st.scopeLink}
      hitSlop={8}
    >
      <MaterialIcons name="info" size={20} color={light.brand} />
      <Txt variant="label" color={light.ink} numberOfLines={1}>
        {t('moreScope')}
      </Txt>
    </Pressable>
  );
}

function Detail({ s }: { s: Service }) {
  const { t, service, serviceDesc, serviceNotes, unitTitle, unit, duration, won, error } = useT();
  // Pay-now (consult_first off): the shown price is the final price, nothing is settled in a consultation.
  const consult = useConsultFirst();
  const router = useRouter();
  const api = useApi();
  const toast = useToast();
  const queryClient = useQueryClient();
  const [busy, setBusy] = useState(false);
  const { signedIn } = useSession();
  const units = s.pricing.units ?? [];
  const [unitIndex, setUnitIndex] = useState(0);
  // A single-option counts service (mattress) starts at one, as its unit picker did.
  const [counts, setCounts] = useState<number[]>(() => units.map(() => (units.length === 1 ? 1 : 0)));
  const type = s.pricing.type;
  const choice = { unit: unitIndex, counts };
  const price = listPrice(s, choice);
  const minutes = listMinutes(s, choice);
  const items = counts.reduce((a, b) => a + b, 0);
  const notes = serviceNotes(s.code);

  /** Question services go to their chooser; the others keep the choice, sign in, then address or wished day. */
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

  return (
    <SafeAreaView style={st.screen}>
      <BackHeader right={<ScopeLink code={s.code} />} />
      <ScrollView contentContainerStyle={st.scroll}>
        <View style={st.head}>
          <Txt variant="headline">{type === 'fixed' || type === 'quote' ? service(s.code) : unitTitle(s.code)}</Txt>
          {serviceDesc(s.code) ? <Txt color={light.inkSoft}>{serviceDesc(s.code)}</Txt> : null}
          {s.max_pyeong ? (
            <Txt variant="small" color={light.inkMuted}>
              {t('dfStudioNote', { max: s.max_pyeong })}
            </Txt>
          ) : null}
          {!signedIn ? (
            <Txt variant="small" color={light.inkMuted}>
              {t('guestSeePrices')}
            </Txt>
          ) : null}
        </View>

        {type === 'fixed' || type === 'quote' ? (
          <View style={st.gutter}>
            <Hero s={s} label={service(s.code)} />
            <View style={st.facts}>
              {type === 'fixed' ? <Fact label={t('dfDuration')} value={duration(minutes)} /> : null}
              {type === 'fixed' ? <View style={st.factRule} /> : null}
              <Fact
                label={t(consult ? 'estimate' : 'dfPriceVat')}
                value={price === null ? t('v1PriceAfterConsult') : won(price)}
                note={price === null ? undefined : t(consult ? 'v1PriceAfterConsult' : 'payNoExtraCharge')}
              />
            </View>
          </View>
        ) : null}

        {type === 'unit'
          ? units.map((u, i) => (
              <ListRow
                key={u.label_key}
                leading={<Icon id={s.code === 'aircon' ? `ac_${u.label_key}` : `svc_${s.code}`} size={36} />}
                title={unit(u.label_key)}
                subtitle={duration(u.minutes)}
                trailing={<Txt weight="700">{won(u.price)}</Txt>}
                selected={i === unitIndex}
                onPress={() => setUnitIndex(i)}
              />
            ))
          : null}

        {type === 'counts' ? (
          <View>
            <Txt variant="small" color={light.inkMuted} style={st.gutter}>
              {t('unitHint')}
            </Txt>
            {units.map((u, i) => (
              <ListRow
                key={u.label_key}
                title={unit(u.label_key)}
                subtitle={`${duration(u.minutes)} · ${won(u.price)}`}
                trailing={
                  <Stepper
                    value={counts[i] ?? 0}
                    max={countCap(s)}
                    label={unit(u.label_key)}
                    onChange={(n) => setCounts((c) => c.map((v, j) => (j === i ? n : v)))}
                  />
                }
              />
            ))}
            {items >= 2 && (s.pricing.multi_discount_bps ?? 0) > 0 ? (
              <Txt weight="700" color={light.brand} style={st.gutter}>
                {t('countsDiscount', { percent: Math.floor((s.pricing.multi_discount_bps ?? 0) / 100) })}
              </Txt>
            ) : null}
          </View>
        ) : null}

        {s.needs_preparation ? (
          <View style={st.band}>
            <Txt variant="small" color={light.inkMuted}>
              {t('dfBasicService')}
            </Txt>
            <Txt variant="small" color={light.inkMuted}>
              {t('prepBody')}
            </Txt>
          </View>
        ) : null}

        {notes.length > 0 ? (
          <View style={st.notes}>
            <Txt weight="700">{t('dfMustCheck')}</Txt>
            {notes.map((n) => (
              <Txt key={n} variant="small" color={light.inkSoft}>
                {`· ${n}`}
              </Txt>
            ))}
          </View>
        ) : null}
      </ScrollView>

      <View style={st.bar}>
        <View style={st.barAmount}>
          {price !== null && (type !== 'counts' || items > 0) ? (
            <>
              <Txt variant="title" weight="800">
                {won(price)}
              </Txt>
              <Txt variant="small" color={light.inkMuted}>
                {[consult ? t('estimate') : null, minutes > 0 ? duration(minutes) : null, t('vatIncluded')]
                  .filter(Boolean)
                  .join(' · ')}
              </Txt>
            </>
          ) : (
            <Txt variant="small" color={light.inkMuted}>
              {consult ? t('v1PriceAfterConsult') : ''}
            </Txt>
          )}
        </View>
        <View style={st.barButton}>
          <PrimaryButton
            label={type === 'fixed' || type === 'quote' ? t(consult ? 'consultAskButton' : 'dfBookNow') : t('next')}
            onPress={() => void next()}
            disabled={type === 'counts' && items === 0}
            busy={busy}
          />
        </View>
      </View>
    </SafeAreaView>
  );
}

/** The photo slot: the console's catalogue photo when set, else the service art on its tint. */
function Hero({ s, label }: { s: Service; label: string }) {
  const url = s.content?.image_url;
  return (
    <View style={[st.hero, { backgroundColor: serviceTint(s.code) }]}>
      {typeof url === 'string' && url.startsWith('https://') ? (
        <Image source={{ uri: url }} style={StyleSheet.absoluteFill} contentFit="cover" accessibilityLabel={label} />
      ) : (
        <Icon id={serviceIcon(s)} size={88} label={label} />
      )}
    </View>
  );
}

function Fact({ label, value, note }: { label: string; value: string; note?: string }) {
  return (
    <View style={st.fact}>
      <Txt variant="small" color={light.inkMuted}>
        {label}
      </Txt>
      <Txt variant="title" weight="800">
        {value}
      </Txt>
      {note ? (
        <Txt variant="small" color={light.inkMuted}>
          {note}
        </Txt>
      ) : null}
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
      <Txt variant="title" color={off ? light.inkMuted : light.ink}>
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

const st = StyleSheet.create({
  scopeLink: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.xs,
    maxWidth: '50%',
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.sm,
  },
  screen: { flex: 1, backgroundColor: light.surface },
  scroll: { paddingBottom: space.xxxl, gap: space.lg },
  head: { paddingHorizontal: space.gutter, gap: space.sm },
  gutter: { paddingHorizontal: space.gutter, gap: space.md },
  hero: {
    aspectRatio: 12 / 7,
    borderRadius: radii.card,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  facts: {
    flexDirection: 'row',
    borderWidth: 1,
    borderColor: light.line,
    borderRadius: radii.card,
    padding: space.lg,
  },
  fact: { flex: 1, gap: 4 },
  factRule: { width: StyleSheet.hairlineWidth, backgroundColor: light.line, marginHorizontal: space.lg },
  band: {
    borderTopWidth: 8,
    borderTopColor: light.surfaceHigh,
    paddingHorizontal: space.gutter,
    paddingTop: space.xl,
    gap: space.md,
  },
  notes: { paddingHorizontal: space.gutter, gap: space.xs },
  bar: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.lg,
    paddingHorizontal: space.gutter,
    paddingVertical: space.md,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: light.line,
  },
  barAmount: { flex: 1 },
  barButton: { flex: 1 },
  stepper: { flexDirection: 'row', alignItems: 'center', gap: space.xs },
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

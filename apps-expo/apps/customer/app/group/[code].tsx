import { useLocalSearchParams } from 'expo-router';
import { useRouter } from '../../src/router';
import { Fragment } from 'react';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { groupTitle, serviceIcon, type Service } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { Chevron, Hairline, Icon, Txt, light, space } from '@uzipsa/ui';

import { useServiceGroups, useServices } from '../../src/api';
import { BackHeader } from '../../src/header';

/** What the customer picks on an options service, as the list's second line says it (c06b, c06c). */
const PICK_WORD: Record<string, MessageKey> = {
  aircon: 'groupPickKind',
  disinfection: 'groupPickKind',
  sofa: 'groupPickSize',
};

/**
 * Services of one home category (c06, c06a–c): every service with its 예상 price line. Question services read
 * "질문에 답하면 예상 금액을 알려 드려요" and open their detail like the others.
 */
export default function GroupScreen() {
  const { code } = useLocalSearchParams<{ code: string }>();
  const router = useRouter();
  const { lang, service } = useT();
  const group = useServiceGroups().data?.find((g) => g.code === code);
  const catalog = useServices().data ?? [];
  const priceLine = usePriceLine();
  const rows = group?.services ?? [];
  return (
    <SafeAreaView edges={['top']} style={s.screen}>
      <BackHeader title={group ? groupTitle(group, lang) : ''} />
      <ScrollView>
        {rows.map((sv, i) => {
          const found = catalog.find((x) => x.code === sv);
          const line = found ? priceLine(found) : '';
          return (
            <Fragment key={sv}>
              {i > 0 ? (
                <View style={s.gutter}>
                  <Hairline />
                </View>
              ) : null}
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={line ? `${service(sv)}, ${line}` : service(sv)}
                onPress={() => router.push(`/service/${sv}`)}
                style={({ pressed }) => [s.row, pressed ? s.pressed : null]}
              >
                <Icon id={serviceIcon(found ?? { code: sv })} size={40} />
                <View style={s.text}>
                  <Txt weight="700">{service(sv)}</Txt>
                  {line ? (
                    <Txt variant="small" color={light.inkMuted}>
                      {line}
                    </Txt>
                  ) : null}
                </View>
                <Chevron />
              </Pressable>
            </Fragment>
          );
        })}
      </ScrollView>
    </SafeAreaView>
  );
}

/** "예상 45,000원 · 2시간", "예상 79,000원부터 · 종류 선택" or the question line. */
function usePriceLine() {
  const { t, won, duration } = useT();
  return (sv: Service): string => {
    const p = sv.pricing;
    if (p.type === 'quote') return t('groupRowQuote');
    if (p.type === 'fixed') {
      if (typeof p.price !== 'number') return '';
      return p.minutes
        ? t('groupRowFixed', { price: won(p.price), duration: duration(p.minutes) })
        : `${t('estimate')} ${won(p.price)}`;
    }
    const units = p.units ?? [];
    if (units.length === 0) return '';
    const pick = t(PICK_WORD[sv.code] ?? 'groupPickCount');
    const low = Math.min(...units.map((u) => u.price));
    return t(units.length === 1 ? 'groupRowOne' : 'groupRowFrom', { price: won(low), pick });
  };
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  gutter: { paddingHorizontal: space.gutter },
  row: {
    minHeight: 56,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingVertical: space.md,
    paddingHorizontal: space.gutter,
  },
  pressed: { backgroundColor: light.surfaceHigh },
  text: { flex: 1, gap: 2 },
});

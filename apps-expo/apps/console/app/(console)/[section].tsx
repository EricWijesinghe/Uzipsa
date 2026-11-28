import { Redirect, useLocalSearchParams } from 'expo-router';
import { StyleSheet, View } from 'react-native';

import { useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Txt, light, space } from '@uzipsa/ui';

import { LegacyConsoleLink } from '../../src/kit';
import { findSection, LANDING } from '../../src/nav';
import { renderScreen } from '../../src/screens';

/** Page header (title + one-line hint) over the section. Unknown or not-allowed sections go to 상담함. */
export default function SectionPage() {
  const { section: slug } = useLocalSearchParams<{ section: string }>();
  const { role } = useSession();
  const { t } = useT();
  const section = findSection(slug, role);
  if (!section) return <Redirect href={`/${LANDING}`} />;
  const screen = renderScreen(section.slug);
  return (
    <View style={s.page}>
      <View style={s.header}>
        <Txt variant="title" accessibilityRole="header">
          {t(section.label)}
        </Txt>
        {section.hint ? (
          <Txt variant="small" color={light.inkMuted} style={s.hint}>
            {t(section.hint)}
          </Txt>
        ) : null}
      </View>
      {screen ? (
        <View style={s.screen}>{screen}</View>
      ) : (
        // Rows V1 keeps folded without a screen (견적 데스크, 파트너, 정산, 재무, 정기 청소 구독, 갱신 일정): the
        // previous console still has them.
        <View style={s.body}>
          <Txt color={light.inkMuted}>{t('sectionSoon')}</Txt>
          <LegacyConsoleLink />
        </View>
      )}
    </View>
  );
}

const s = StyleSheet.create({
  page: { flex: 1 },
  header: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'baseline',
    gap: space.md,
    paddingHorizontal: space.xl,
    paddingVertical: space.lg,
    backgroundColor: light.surface,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  hint: { flexShrink: 1 },
  body: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: space.xl },
  screen: { flex: 1 },
});

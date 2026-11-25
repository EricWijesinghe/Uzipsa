import { Redirect, useLocalSearchParams } from 'expo-router';
import { StyleSheet, View } from 'react-native';

import { useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Txt, light, space } from '@uzipsa/ui';

import { findSection, LANDING } from '../../src/nav';

/** Page header (title + one-line hint) over the section. Unknown or not-allowed sections go to 상담함. */
export default function SectionPage() {
  const { section: slug } = useLocalSearchParams<{ section: string }>();
  const { role } = useSession();
  const { t } = useT();
  const section = findSection(slug, role);
  if (!section) return <Redirect href={`/${LANDING}`} />;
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
      <View style={s.body}>
        {/* shortcut: each section's screen is ported in its milestone (M3–M8); the shell and routes are final. */}
        <Txt color={light.inkMuted}>{t('sectionSoon')}</Txt>
      </View>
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
});

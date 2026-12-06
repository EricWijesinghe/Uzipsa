import { Redirect, useLocalSearchParams } from 'expo-router';
import { Component, useState, type ReactNode } from 'react';
import { StyleSheet, View } from 'react-native';

import { adminFeatures, useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { EmptyState, ErrorRetry, Txt, light, space } from '@uzipsa/ui';
import { GlassSurface } from '@uzipsa/ui/src/glass';

import { DetailOpenContext, LegacyConsoleLink, useAdmin, useWide } from '../../src/kit';
import { findSection, isGated, LANDING } from '../../src/nav';
import { renderScreen } from '../../src/screens';

/**
 * Page header (wide: title and hint on one line, design v1.9) and the section. On a phone the title sits in the top
 * bar and only a short hint stays here, so the list starts near the top. Unknown or not-allowed sections go to 상담함.
 */
export default function SectionPage() {
  const { section: slug } = useLocalSearchParams<{ section: string }>();
  const { role } = useSession();
  const { t } = useT();
  const wide = useWide();
  const [detailOpen, setDetailOpen] = useState(false);
  const features = useAdmin(['features'], adminFeatures);
  const section = findSection(slug, role, features.data?.features, features.data?.viewer_is_developer === true);
  // A switched-on section opened by its link waits for the switches instead of bouncing to 상담함.
  if (!section && features.isPending && isGated(slug)) return null;
  if (!section) return <Redirect href={`/${LANDING}`} />;
  const screen = renderScreen(section.slug);
  return (
    <View style={s.page}>
      {wide || (section.hint && !detailOpen) ? (
        // The same bar glass as the top bar above it (opaque with glass off), not a flat white strip.
        <GlassSurface material="bar" edge="bottom" style={[s.header, wide ? s.headerWide : s.headerNarrow]}>
          {wide ? (
            <Txt variant="title" accessibilityRole="header">
              {t(section.label)}
            </Txt>
          ) : null}
          {section.hint ? (
            <Txt variant="small" color={light.inkMuted} numberOfLines={wide ? undefined : 1} style={s.hint}>
              {t(section.hint)}
            </Txt>
          ) : null}
        </GlassSurface>
      ) : null}
      {screen ? (
        <SectionBoundary key={section.slug}>
          <DetailOpenContext.Provider value={setDetailOpen}>
            <View style={s.screen}>{screen}</View>
          </DetailOpenContext.Provider>
        </SectionBoundary>
      ) : (
        // Rows V1 keeps folded without a screen (파트너): the
        // previous console still has them.
        <EmptyState art message={t('sectionSoon')} action={<LegacyConsoleLink centered />} />
      )}
    </View>
  );
}

/** One failing screen shows an error with a retry instead of blanking the whole console. */
class SectionBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  override state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  override render() {
    return this.state.failed ? <SectionFailed onRetry={() => this.setState({ failed: false })} /> : this.props.children;
  }
}

function SectionFailed({ onRetry }: { onRetry: () => void }) {
  const { t } = useT();
  return <ErrorRetry message={t('errorGeneric')} retryLabel={t('retry')} onRetry={onRetry} />;
}

const s = StyleSheet.create({
  page: { flex: 1 },
  header: {
    gap: 2,
    paddingHorizontal: space.xl,
    paddingVertical: space.lg,
  },
  // Design v1.9: 60 tall, the title and its hint on one line.
  headerWide: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 14,
    minHeight: 60,
    paddingVertical: 0,
    paddingHorizontal: space.xxl,
  },
  headerNarrow: { paddingVertical: space.sm },
  hint: { flexShrink: 1 },
  screen: { flex: 1 },
});

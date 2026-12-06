import type { ReactNode } from 'react';
import { KeyboardAvoidingView, RefreshControl, ScrollView, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { v1Stage, STAGE_KEYS, type StageInput } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { ErrorRetry, StatusPill, Txt, light, space } from '@uzipsa/ui';
import { Shimmer } from '@uzipsa/ui/src/glass';

import { BackHeader } from './header';

/** A pushed screen: back arrow and title, scrolling body, optional fixed footer (one primary button). */
export function Screen({
  title,
  right,
  footer,
  children,
  onRefresh,
  refreshing = false,
  onBack,
}: {
  title?: string;
  onBack?: () => void;
  right?: ReactNode;
  footer?: ReactNode;
  children: ReactNode;
  onRefresh?: () => void;
  refreshing?: boolean;
}) {
  return (
    <SafeAreaView style={s.screen}>
      <BackHeader title={title} right={right} onBack={onBack} />
      {/* Android draws edge to edge (targetSdk 36), so the window no longer shrinks for the keyboard: padding keeps
          the focused field and the footer button above it on both platforms. */}
      <KeyboardAvoidingView style={s.screen} behavior="padding">
        <ScrollView
          contentContainerStyle={s.body}
          keyboardShouldPersistTaps="handled"
          refreshControl={onRefresh ? <RefreshControl refreshing={refreshing} onRefresh={onRefresh} /> : undefined}
        >
          {children}
        </ScrollView>
        {footer ? <View style={s.footer}>{footer}</View> : null}
      </KeyboardAvoidingView>
    </SafeAreaView>
  );
}

/** Skeleton rows that breathe while loading, or an error card with retry, for a query that has no data yet. */
export function Loading({ error, onRetry }: { error?: unknown; onRetry: () => void }) {
  const { t, error: message } = useT();
  if (error) return <ErrorRetry message={message(error)} retryLabel={t('retry')} onRetry={onRetry} />;
  return (
    <View style={s.skeleton} accessibilityState={{ busy: true }}>
      {SKELETON_ROWS.map((h, i) => (
        <Shimmer key={i} height={h} />
      ))}
    </View>
  );
}

/** A titled group of rows. */
export function Section({ title, children }: { title?: string; children: ReactNode }) {
  return (
    <View style={s.section}>
      {title ? (
        <Txt variant="titleSmall" weight="700" accessibilityRole="header">
          {title}
        </Txt>
      ) : null}
      {children}
    </View>
  );
}

/** The V1 status name on its pill (상담 중, 결제 요청, 결제 완료, 서비스 완료, 취소). */
export function StageChip({ booking }: { booking: StageInput }) {
  const { t } = useT();
  const stage = v1Stage(booking);
  return <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} />;
}

/** Request tracker (3 steps): 상담요청 → 예약확정 → 서비스 완료; the current one bold. */
export function Steps({ current }: { current: number }) {
  const { t } = useT();
  const labels = [t('bkStepConsult'), t('bkStepConfirmed'), t('bkStepCompleted')];
  return (
    <View style={s.steps} accessibilityRole="progressbar" accessibilityValue={{ min: 1, max: 3, now: current + 1 }}>
      {labels.map((label, i) => (
        <View key={label} style={s.step}>
          <View style={[s.dot, i <= current ? s.dotOn : null]} />
          <Txt
            variant="small"
            weight={i === current ? '700' : undefined}
            color={i <= current ? light.ink : light.inkMuted}
          >
            {label}
          </Txt>
        </View>
      ))}
    </View>
  );
}

const DOT = 10;
const SKELETON_ROWS = [72, 72, 48] as const;

const s = StyleSheet.create({
  steps: { flexDirection: 'row', justifyContent: 'space-between' },
  step: { flex: 1, alignItems: 'center', gap: space.xs },
  dot: { width: DOT, height: DOT, borderRadius: DOT / 2, backgroundColor: light.line },
  dotOn: { backgroundColor: light.brand },
  screen: { flex: 1, backgroundColor: light.surface },
  body: { padding: space.gutter, gap: space.lg, paddingBottom: space.huge },
  footer: {
    padding: space.gutter,
    gap: space.sm,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: light.line,
    backgroundColor: light.surface,
  },
  skeleton: { padding: space.gutter, gap: space.md },
  section: { gap: space.sm },
});

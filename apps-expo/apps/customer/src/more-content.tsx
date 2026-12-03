import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import type { ContentItem } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, FilterChips, Hairline, ListRow, Txt, light, space } from '@uzipsa/ui';

import { pick, useContent } from './api';
import { dayLabel } from './payments';
import { Loading } from './screen';

type NewsKind = 'notice' | 'tip';
type Filter = 'all' | NewsKind;
const KIND_LABEL: Record<NewsKind, MessageKey> = { notice: 'dhNoticeTag', tip: 'moreTips' };
/** The answer sits 6 under its title (m08, m08a). */
const ANSWER_GAP = 6;
/** Same height as ListRow. */
const ROW_HEIGHT = 56;

/** A row that opens its text in place: small label, title, then the text; the open row is tinted (m08a). */
function OpenRow({
  label,
  title,
  text,
  open,
  onPress,
}: {
  label: string;
  title: string;
  text: string;
  open: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ expanded: open }}
      onPress={onPress}
      style={[s.row, open ? s.rowOn : null]}
    >
      <View style={s.grow}>
        <Txt variant="small" color={light.inkMuted}>
          {label}
        </Txt>
        <Txt weight={open ? '700' : undefined}>{title}</Txt>
        {open ? (
          <Txt variant="small" color={light.inkSoft} style={s.answer}>
            {text}
          </Txt>
        ) : null}
      </View>
      <Txt variant="title" color={light.inkMuted} accessible={false}>
        {open ? '⌃' : '›'}
      </Txt>
    </Pressable>
  );
}

/**
 * 우집사 소식 (m08a): notices and cleaning tips in one list, newest first, split by chips; a row opens its text.
 * `first` is the chip the caller opened it on.
 */
export function News({ first }: { first: Filter }) {
  const { t, lang } = useT();
  const notices = useContent('notice');
  const tips = useContent('tip');
  const [filter, setFilter] = useState<Filter>(first);
  const [open, setOpen] = useState<string | null>(null);
  const loading = notices.data === undefined || tips.data === undefined;
  const items = [
    ...(notices.data ?? []).map((c) => ({ c, kind: 'notice' as const })),
    ...(tips.data ?? []).map((c) => ({ c, kind: 'tip' as const })),
  ]
    .filter((x) => filter === 'all' || x.kind === filter)
    .sort((a, b) => (b.c.created_at ?? '').localeCompare(a.c.created_at ?? ''));
  return (
    <>
      <FilterChips
        inset={0}
        options={[
          { key: 'all', label: t('faqAll') },
          { key: 'notice', label: t('dhNoticeTag') },
          { key: 'tip', label: t('moreTips') },
        ]}
        value={filter}
        onChange={setFilter}
      />
      <Hairline />
      {loading ? (
        <Loading
          error={notices.error ?? tips.error}
          onRetry={() => void Promise.all([notices.refetch(), tips.refetch()])}
        />
      ) : null}
      {!loading && items.length === 0 ? <EmptyState message={t('noContent')} /> : null}
      {items.map(({ c, kind }, i) => (
        <View key={c.id}>
          {i > 0 ? <Hairline /> : null}
          <OpenRow
            label={[t(KIND_LABEL[kind]), c.created_at ? dayLabel(c.created_at, lang) : ''].filter(Boolean).join(' · ')}
            title={pick(c.title, lang)}
            text={pick(c.body?.text, lang)}
            open={open === c.id}
            onPress={() => setOpen(open === c.id ? null : c.id)}
          />
        </View>
      ))}
    </>
  );
}

/** The documents of 약관·개인정보 처리방침 (m08b), by the console's legal slug. */
export const LEGAL_DOCS = [
  { slug: 'terms', title: 'legalTerms' },
  { slug: 'privacy', title: 'morePrivacy' },
  { slug: 'marketing', title: 'legalMarketing' },
  { slug: 'licenses', title: 'moreLicenses' },
] as const satisfies readonly { slug: string; title: MessageKey }[];

/** 약관·개인정보 처리방침 (m08b): one row per document; a row opens its text in the app (m08c). */
export function LegalList() {
  const { t } = useT();
  const router = useRouter();
  return LEGAL_DOCS.map((d, i) => (
    <View key={d.slug}>
      {i > 0 ? <Hairline /> : null}
      <ListRow
        inset={0}
        title={t(d.title)}
        onPress={() => router.push({ pathname: '/legal/[slug]', params: { slug: d.slug } })}
      />
    </View>
  ));
}

/** The newest published legal text with this slug. */
export const legalDoc = (items: readonly ContentItem[] | undefined, slug: string) =>
  items?.find((c) => (c as ContentItem & { slug?: unknown }).slug === slug);

const s = StyleSheet.create({
  row: {
    minHeight: ROW_HEIGHT,
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: space.md,
    paddingVertical: space.md,
  },
  rowOn: { backgroundColor: light.primaryTint, marginHorizontal: -space.gutter, paddingHorizontal: space.gutter },
  grow: { flex: 1 },
  answer: { marginTop: ANSWER_GAP },
});

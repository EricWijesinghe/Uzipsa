import { useLocalSearchParams } from 'expo-router';
import { useState } from 'react';

import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, ListRow } from '@uzipsa/ui';

import { pick, useContent } from '../../src/api';
import { Loading, Screen } from '../../src/screen';

const KINDS = {
  notice: 'moreNotices',
  tip: 'moreTips',
  faq: 'moreFaq',
  legal: 'morePrivacy',
} as const satisfies Record<string, MessageKey>;
type Kind = keyof typeof KINDS;
const isKind = (k: unknown): k is Kind => typeof k === 'string' && k in KINDS;

/** 공지사항, 청소 팁, 자주 묻는 질문, 약관·개인정보 처리방침: console content of one kind; a row opens its text. */
export default function ContentList() {
  const { kind: raw } = useLocalSearchParams<{ kind: string }>();
  const kind: Kind = isKind(raw) ? raw : 'notice';
  const { t, lang } = useT();
  const content = useContent(kind);
  const [open, setOpen] = useState<string | null>(null);
  return (
    <Screen title={t(KINDS[kind])} onRefresh={() => void content.refetch()} refreshing={content.isRefetching}>
      {content.data === undefined ? <Loading error={content.error} onRetry={() => void content.refetch()} /> : null}
      {content.data?.length === 0 ? <EmptyState message={t('noContent')} /> : null}
      {(content.data ?? []).map((c) => (
        <ListRow
          key={c.id}
          title={pick(c.title, lang)}
          subtitle={open === c.id ? pick(c.body?.text, lang) : c.created_at?.slice(0, 10).replace(/-/g, '.')}
          selected={open === c.id}
          onPress={() => setOpen(open === c.id ? null : c.id)}
        />
      ))}
    </Screen>
  );
}

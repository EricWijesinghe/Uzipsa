import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useLocalSearchParams } from 'expo-router';
import { useState } from 'react';

import { useT } from '@uzipsa/i18n';
import { EmptyState, ListRow, light } from '@uzipsa/ui';

import { pick, useContent } from '../../src/api';
import { LegalList, News } from '../../src/more-content';
import { Loading, Screen } from '../../src/screen';

/** 자주 묻는 질문 (m08): console FAQ; a row opens its answer. */
function Faq() {
  const { t, lang } = useT();
  const content = useContent('faq');
  const [open, setOpen] = useState<string | null>(null);
  return (
    <Screen title={t('moreFaq')} onRefresh={() => void content.refetch()} refreshing={content.isRefetching}>
      {content.data === undefined ? <Loading error={content.error} onRetry={() => void content.refetch()} /> : null}
      {content.data?.length === 0 ? <EmptyState art="faq_bubble" message={t('noContent')} /> : null}
      {(content.data ?? []).map((c) => (
        <ListRow
          key={c.id}
          title={pick(c.title, lang)}
          subtitle={open === c.id ? pick(c.body?.text, lang) : undefined}
          selected={open === c.id}
          inset={0}
          // It opens in place: the chevron points down, and up once open (not the arrow of a page that opens).
          trailing={
            <MaterialIcons name={open === c.id ? 'expand-less' : 'expand-more'} size={24} color={light.inkMuted} />
          }
          onPress={() => setOpen(open === c.id ? null : c.id)}
        />
      ))}
    </Screen>
  );
}

/**
 * Content pages from 더보기 and home: faq (m08), news (m08a: notices and tips; `notice` and `tip` open it on that
 * chip) and legal (m08b, the list of documents).
 */
export default function ContentList() {
  const { kind } = useLocalSearchParams<{ kind: string }>();
  const { t, brand } = useT();
  if (kind === 'faq') return <Faq />;
  if (kind === 'legal') {
    return (
      <Screen title={t('moreLegal')}>
        <LegalList />
      </Screen>
    );
  }
  return (
    <Screen title={t('dhHomeNews', { brand })}>
      <News first={kind === 'notice' || kind === 'tip' ? kind : 'all'} />
    </Screen>
  );
}

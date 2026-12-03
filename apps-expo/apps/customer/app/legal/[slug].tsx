import { useLocalSearchParams } from 'expo-router';
import { StyleSheet, View } from 'react-native';

import { useT } from '@uzipsa/i18n';
import { EmptyState, Txt, light } from '@uzipsa/ui';

import { pick, useContent } from '../../src/api';
import { LEGAL_DOCS, legalDoc } from '../../src/more-content';
import { Loading, Screen } from '../../src/screen';

/** Heading and text sit 6 apart in an article (m08c). */
const PARA_GAP = 6;

/** "2026년 12월 1일" / "December 1, 2026". */
const longDate = (at: string, lang: 'ko' | 'en') =>
  new Intl.DateTimeFormat(lang === 'ko' ? 'ko-KR' : 'en-US', {
    year: 'numeric',
    month: 'long',
    day: 'numeric',
    timeZone: 'Asia/Seoul',
  }).format(new Date(at));

/**
 * 약관 본문 (m08c): the document picked on m08b, inside the app (not a web link). Paragraphs are split on blank lines;
 * a paragraph of several lines reads its first line as the article heading.
 */
export default function LegalText() {
  const { slug } = useLocalSearchParams<{ slug: string }>();
  const { t, lang } = useT();
  const content = useContent('legal');
  const doc = LEGAL_DOCS.find((d) => d.slug === slug);
  const item = legalDoc(content.data, slug ?? '');
  const text = item ? pick(item.body?.text, lang) : '';
  return (
    <Screen title={doc ? t(doc.title) : t('moreLegal')}>
      {content.data === undefined ? <Loading error={content.error} onRetry={() => void content.refetch()} /> : null}
      {content.data && !text ? <EmptyState message={t('noContent')} /> : null}
      {item?.created_at && text ? (
        <Txt variant="small" color={light.inkMuted}>
          {t('legalEffective', { date: longDate(item.created_at, lang) })}
        </Txt>
      ) : null}
      {text
        .split(/\n\s*\n/)
        .map((p) => p.trim())
        .filter(Boolean)
        .map((p, i) => {
          const [head, ...rest] = p.split('\n');
          return (
            <View key={i} style={s.para}>
              {rest.length > 0 ? <Txt weight="700">{head}</Txt> : null}
              <Txt color={light.inkSoft}>{rest.length > 0 ? rest.join('\n') : head}</Txt>
            </View>
          );
        })}
    </Screen>
  );
}

const s = StyleSheet.create({ para: { gap: PARA_GAP } });

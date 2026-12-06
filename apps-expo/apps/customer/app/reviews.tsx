import { useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { FlatList, StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { publicProof, publicReviews, useApi } from '@uzipsa/api';
import { seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { EmptyState, FilterChips, Txt, light, space } from '@uzipsa/ui';

import { useServices } from '../src/api';
import { monthDay } from '../src/flow';
import { BackHeader } from '../src/header';
import { asReview, reviewMeta, type PublicReview } from '../src/home-reviews';
import { ReviewLine, Stars } from '../src/review-parts';
import { Loading } from '../src/screen';

const ALL = 'all';
/** Load the next page this far (px) before the end of the list. */
const MORE_AT = 0.5;

/**
 * 후기 전체 (c26a): the average with its stars and the count, chips by service, then every review newest first with its
 * day; scrolling down loads more.
 */
export default function Reviews() {
  const { t, service, lang } = useT();
  const api = useApi();
  const [only, setOnly] = useState(ALL);
  const proof = useQuery({ queryKey: ['public-proof'], queryFn: () => publicProof(api) }).data;
  const pages = useInfiniteQuery({
    queryKey: ['public-reviews'],
    queryFn: ({ pageParam }) => publicReviews(api, pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.next ?? undefined,
  });
  const all = (pages.data?.pages ?? [])
    .flatMap((p) => p.items.map(asReview))
    .filter((r): r is PublicReview => r !== null);
  const codes = new Set(all.map((r) => r.service_code).filter((c): c is string => !!c));
  const order = (useServices().data ?? []).map((sv) => sv.code).filter((c) => codes.has(c));
  const chips = [...order, ...[...codes].filter((c) => !order.includes(c))];
  // shortcut: the chips filter the pages loaded so far; add a server `service` filter if one service's reviews run long.
  const shown = only === ALL ? all : all.filter((r) => r.service_code === only);
  const short = (code: string) => {
    const key = `svcShort_${code}`;
    const v = t(key as MessageKey);
    return v === key ? service(code) : v;
  };
  const rating = typeof proof?.rating === 'number' ? proof.rating : null;
  const count = typeof proof?.review_count === 'number' ? proof.review_count : null;
  const more = () => {
    if (pages.hasNextPage && !pages.isFetchingNextPage) void pages.fetchNextPage();
  };
  return (
    <SafeAreaView style={s.screen}>
      <BackHeader title={t('reviewsTitle')} />
      <FlatList
        testID="reviews"
        data={shown}
        keyExtractor={(r) => r.booking_id}
        onEndReached={more}
        onEndReachedThreshold={MORE_AT}
        ListHeaderComponent={
          <View>
            {rating !== null && count !== null ? (
              <View style={s.summary}>
                <Txt variant="amount">{rating.toFixed(1)}</Txt>
                <View>
                  <Stars value={rating} />
                  <Txt variant="small" color={light.inkMuted}>
                    {t('reviewsCount', { count })}
                  </Txt>
                </View>
              </View>
            ) : null}
            {chips.length > 0 ? (
              <FilterChips
                options={[{ key: ALL, label: t('reviewsAll') }, ...chips.map((c) => ({ key: c, label: short(c) }))]}
                value={only}
                onChange={setOnly}
              />
            ) : null}
          </View>
        }
        ListEmptyComponent={
          pages.data === undefined ? (
            <Loading error={pages.error} onRetry={() => void pages.refetch()} />
          ) : (
            <EmptyState art="tip_bulb" message={t('reviewsEmpty')} />
          )
        }
        renderItem={({ item, index }) => (
          <View style={s.row}>
            <ReviewLine
              body={item.body}
              meta={reviewMeta(
                item,
                service,
                item.created_at ? [monthDay(seoulDate(new Date(item.created_at)), lang)] : [],
              )}
              last={index === shown.length - 1}
            />
          </View>
        )}
        contentContainerStyle={s.list}
      />
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  summary: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingHorizontal: space.gutter,
    paddingBottom: space.md,
  },
  list: { paddingBottom: space.huge },
  row: { paddingHorizontal: space.gutter },
});

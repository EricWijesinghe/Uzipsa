import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { Pressable, StyleSheet, View } from 'react-native';

import { publicProof, useApi, type Json } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { Txt, light, space } from '@uzipsa/ui';

import { ReviewLine } from './review-parts';

/** The three promises under the reviews (c26): a check mark and one line each, no coloured tiles. */
const PROMISES: readonly MessageKey[] = ['homePromiseVat', 'homePromiseCancel', 'homePromiseCard'];

export interface PublicReview {
  booking_id: string;
  rating: number;
  body: string;
  name: string;
  service_code?: string | null;
  created_at?: string;
}

/** A review row as the server sends it; anything malformed is dropped. */
export function asReview(row: unknown): PublicReview | null {
  const r = (typeof row === 'object' && row !== null ? row : {}) as Json;
  if (typeof r.booking_id !== 'string' || typeof r.rating !== 'number' || typeof r.body !== 'string') return null;
  return {
    booking_id: r.booking_id,
    rating: r.rating,
    body: r.body,
    name: typeof r.name === 'string' ? r.name : '',
    service_code: typeof r.service_code === 'string' ? r.service_code : null,
    created_at: typeof r.created_at === 'string' ? r.created_at : undefined,
  };
}

/** "★ 5 · 윤*윤 · 주방 청소": the parts the review has. */
export const reviewMeta = (r: PublicReview, service: (code: string) => string, extra: string[] = []) =>
  [`★ ${r.rating}`, r.name, ...(r.service_code ? [service(r.service_code)] : []), ...extra]
    .filter((p) => p)
    .join(' · ');

/**
 * 홈 아래쪽 (c26): 최근 후기 with the average, the count and this month's homes when the server has enough to show
 * (under its minimum they come back null and stay hidden), the customers' words largest, then the three promises.
 */
export function HomeReviews() {
  const { t, service } = useT();
  const api = useApi();
  const router = useRouter();
  const proof = useQuery({ queryKey: ['public-proof'], queryFn: () => publicProof(api) }).data;
  const reviews = (Array.isArray(proof?.reviews) ? proof.reviews : [])
    .map(asReview)
    .filter((r): r is PublicReview => r !== null);
  const rating = typeof proof?.rating === 'number' ? proof.rating : null;
  const count = typeof proof?.review_count === 'number' ? proof.review_count : null;
  const homes = typeof proof?.homes_this_month === 'number' ? proof.homes_this_month : null;
  return (
    <>
      {reviews.length > 0 ? (
        <View style={s.sec}>
          <View style={s.head}>
            <Txt variant="titleSmall" weight="700" accessibilityRole="header">
              {t('homeReviewsTitle')}
            </Txt>
            <Pressable accessibilityRole="link" onPress={() => router.push('/reviews')} hitSlop={12}>
              <Txt variant="label" color={light.brand}>
                {t('homeReviewsAll')}
              </Txt>
            </Pressable>
          </View>
          {rating !== null && count !== null ? (
            <Txt variant="small" color={light.inkMuted} style={s.pull}>
              {t('homeReviewsAverage', { rating: rating.toFixed(1), count })}
            </Txt>
          ) : null}
          {homes !== null ? <Txt weight="700">{t('homeReviewsHomes', { count: homes })}</Txt> : null}
          <View style={s.list}>
            {reviews.map((r, i) => (
              <ReviewLine
                key={r.booking_id}
                body={r.body}
                meta={reviewMeta(r, service)}
                last={i === reviews.length - 1}
              />
            ))}
          </View>
        </View>
      ) : null}
      <View style={[s.sec, s.promises]}>
        {PROMISES.map((k) => (
          <View key={k} style={s.check}>
            <MaterialIcons name="check" size={20} color={light.brand} style={s.tick} />
            <Txt style={s.grow}>{t(k)}</Txt>
          </View>
        ))}
      </View>
    </>
  );
}

const s = StyleSheet.create({
  sec: { paddingTop: space.sm, paddingBottom: space.xl, paddingHorizontal: space.gutter, gap: space.sm },
  head: { flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between', gap: space.sm },
  pull: { marginTop: -space.xs },
  list: { marginTop: space.sm },
  promises: { gap: 10, paddingTop: space.xl },
  check: { flexDirection: 'row', gap: space.sm, alignItems: 'flex-start' },
  tick: { marginTop: 1 },
  grow: { flex: 1 },
});

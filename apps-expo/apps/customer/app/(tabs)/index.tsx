import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Image } from 'expo-image';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { Pressable, RefreshControl, ScrollView, StyleSheet, View, useWindowDimensions } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { useApi, useSession } from '@uzipsa/api';
import {
  couponUsable,
  dDay,
  groupTitle,
  isActive,
  serviceIcon,
  v1Stage,
  type Coupon,
  type ServiceGroup,
} from '@uzipsa/domain';
import { useT, type Lang } from '@uzipsa/i18n';
import { Hairline, Icon, PrimaryButton, SecondaryButton, TextButton, Txt, light, radii, space } from '@uzipsa/ui';
import { FlowIn, FlowPressable, flowFade, flowTo, pressScale, TAB_BAR_SPACE, useGlassLook } from '@uzipsa/ui/src/glass';

import {
  pick,
  pickServiceCode,
  useBookings,
  useContent,
  useCoupons,
  useServiceGroups,
  useServices,
  type ContentItem,
} from '../../src/api';
import { useOpenChat } from '../../src/chat';
import { ClaimButton, couponKindOf } from '../../src/coupon-claim';
import { bookingPath, whenLabel } from '../../src/flow';
import { HomeReviews } from '../../src/home-reviews';
import { couponName } from '../../src/pay';
import { Loading } from '../../src/screen';
import { requireSignIn } from '../../src/sign-in';

type View_ = 'all' | 'coupons';
// The customer app's desktop column (app/_layout.tsx): banners page by its width, not the window's.
const DESKTOP_COLUMN = 720;

/**
 * Home (c01, c05, c05b): 전체 / 내 쿠폰함 switch and bell, service groups, the open booking card, recommended services,
 * banners, news. 내 쿠폰함 swaps the content below the switch in place (c01a guest, c05a member).
 */
export default function Home() {
  const { t } = useT();
  const router = useRouter();
  const api = useApi();
  const [view, setView] = useState<View_>('all');
  const groups = useServiceGroups();
  const banners = useContent('banner');
  const notices = useContent('notice');
  const tips = useContent('tip');
  const look = useGlassLook();
  const items = banners.data ?? [];
  const refreshing = groups.isRefetching || banners.isRefetching || notices.isRefetching;
  const refresh = () => {
    void groups.refetch();
    void banners.refetch();
    void notices.refetch();
    void tips.refetch();
  };

  return (
    <SafeAreaView edges={['top']} style={[s.screen, look.page]}>
      <View style={s.header}>
        <View style={[s.toggle, look.track]} accessibilityRole="tablist">
          {(['all', 'coupons'] as const).map((v) => (
            <Pressable
              key={v}
              accessibilityRole="tab"
              accessibilityState={{ selected: view === v }}
              // The other half dissolves in (web) instead of cutting.
              onPress={() => view !== v && flowFade(() => setView(v))}
              style={[s.toggleItem, view === v ? [s.toggleOn, look.card] : null]}
            >
              <Txt variant="body" weight={view === v ? '700' : '500'} color={view === v ? light.ink : light.inkMuted}>
                {v === 'all' ? t('dhHomeAll') : t('homeCoupons')}
              </Txt>
            </Pressable>
          ))}
        </View>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={t('nAlerts')}
          hitSlop={8}
          onPress={() =>
            void requireSignIn(router, api.session, 'generic').then((ok) => ok && router.push('/notifications'))
          }
        >
          <MaterialIcons name="notifications-none" size={28} color={light.ink} />
        </Pressable>
      </View>
      <ScrollView
        contentContainerStyle={s.scroll}
        refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}
      >
        {view === 'all' ? (
          <FlowIn key="all">
            {/* Skeleton while loading and the same error card as every list (no pop-in, one error look). */}
            {groups.data === undefined ? (
              <Loading error={groups.error} onRetry={() => void groups.refetch()} />
            ) : (
              <GroupGrid groups={groups.data} />
            )}
            {/* The sections rise in one after another (the grid's tiles stagger on their own). */}
            <FlowIn index={2}>
              <Upcoming />
              <View style={s.gutter}>
                <Hairline />
              </View>
            </FlowIn>
            <FlowIn index={3}>
              <Recommended picks={items.filter((b) => pickServiceCode(b) !== null)} />
            </FlowIn>
            <FlowIn index={4}>
              <Banners items={items.filter((b) => pickServiceCode(b) === null)} />
            </FlowIn>
            <FlowIn index={5}>
              <HomeReviews />
              <News notice={notices.data?.[0]} tip={tips.data?.[0]} />
            </FlowIn>
          </FlowIn>
        ) : (
          <FlowIn key="coupons">
            <CouponBox />
          </FlowIn>
        )}
      </ScrollView>
    </SafeAreaView>
  );
}

function GroupGrid({ groups }: { groups: readonly ServiceGroup[] }) {
  const router = useRouter();
  const { t, lang } = useT();
  // The tapped tile's art grows into the service page's art (web; native slides the page in).
  const open = (g: ServiceGroup, from: unknown) => {
    const only = g.services.length === 1 ? g.services[0] : undefined;
    if (g.chooser === 'direct' && only) flowTo(() => router.push(`/service/${only}`), from, `svc-${only}`);
    else flowTo(() => router.push(`/group/${g.code}`));
  };
  return (
    <View style={s.grid}>
      {groups.map((g, i) => (
        <FlowIn key={g.code} index={i} style={s.gridItem}>
          <FlowPressable accessibilityRole="button" onPress={(e) => open(g, e.currentTarget)} style={s.gridTap}>
            <Icon id={g.icon} size={60} />
            {g.badge ? (
              <View style={s.hot}>
                <Txt variant="label" color="#FFFFFF" style={s.hotText}>
                  {g.badge === 'HOT' ? t('dhBadgeHot') : t('dhBadgeNew')}
                </Txt>
              </View>
            ) : null}
            <Txt variant="small" weight="600" style={s.center} numberOfLines={3}>
              {groupTitle(g, lang)}
            </Txt>
          </FlowPressable>
        </FlowIn>
      ))}
    </View>
  );
}

/**
 * The next open booking (c05): an unpaid request reads 상담 중인 요청 with the wished day; a paid one 다가오는 예약 · D-n.
 * The card opens the booking, 상담 열기 its chat. Nothing is drawn without one (c05b).
 */
function Upcoming() {
  const router = useRouter();
  const openChat = useOpenChat();
  const look = useGlassLook();
  const { t, lang, service } = useT();
  const next = (useBookings().data ?? [])
    .filter(isActive)
    .sort((a, b) => a.visit_date.localeCompare(b.visit_date) || a.start_hour - b.start_hour)[0];
  if (!next) return null;
  const paid = v1Stage(next) === 'paid';
  const days = dDay(next.visit_date);
  return (
    <View style={[s.gutter, s.upcoming]}>
      <FlowPressable
        accessibilityRole="button"
        scale={pressScale.card}
        onPress={() => flowTo(() => router.push(bookingPath(next)))}
        style={[s.card, look.card]}
      >
        <Txt variant="label" weight="400" color={light.inkMuted}>
          {paid ? `${t('homeUpcoming')} · ${t('dDay', { days: Math.max(0, days) })}` : t('homeRequestWaiting')}
        </Txt>
        <Txt variant="titleSmall" weight="700">
          {whenLabel(next, t, lang)}
        </Txt>
        <View style={s.cardFoot}>
          <View style={s.cardService}>
            <Txt color={light.inkSoft}>{service(next.service_code)}</Txt>
            <MaterialIcons name="chevron-right" size={18} color={light.inkSoft} />
          </View>
          <SecondaryButton label={t('homeOpenChat')} onPress={() => void openChat(next.service_code, next.id)} />
        </View>
      </FlowPressable>
    </View>
  );
}

/** 추천 서비스: every console pick whose service is in the catalogue, art without a backdrop. */
function Recommended({ picks }: { picks: readonly ContentItem[] }) {
  const router = useRouter();
  const { t, lang, service } = useT();
  const services = useServices().data ?? [];
  const rows = picks
    .map((p) => ({ p, sv: services.find((x) => x.code === pickServiceCode(p)) }))
    .filter((r) => r.sv !== undefined);
  if (rows.length === 0) return null;
  return (
    <View style={s.rec}>
      <Txt variant="titleSmall" weight="700" accessibilityRole="header">
        {t('dhHomeRecommended')}
      </Txt>
      {rows.map(({ p, sv }) =>
        sv ? (
          <FlowPressable
            key={p.id}
            accessibilityRole="button"
            scale={pressScale.card}
            onPress={(e) => flowTo(() => router.push(`/service/${sv.code}`), e.currentTarget, `svc-${sv.code}`)}
            style={s.recRow}
          >
            <Icon id={serviceIcon(sv)} size={60} />
            <View style={s.recText}>
              <Txt weight="700">{pick(p.title, lang) || service(sv.code)}</Txt>
              {pick(p.body?.text, lang) ? (
                <Txt variant="small" color={light.inkSoft}>
                  {pick(p.body?.text, lang)}
                </Txt>
              ) : null}
            </View>
            <MaterialIcons name="chevron-right" size={22} color={light.inkMuted} />
          </FlowPressable>
        ) : null,
      )}
    </View>
  );
}

/** Banner carousel on the light grey surface with a page counter; it stays out when there are none. */
function Banners({ items }: { items: readonly ContentItem[] }) {
  const { lang } = useT();
  const look = useGlassLook();
  const { width: screen } = useWindowDimensions();
  const width = Math.min(screen, DESKTOP_COLUMN);
  const [page, setPage] = useState(0);
  if (items.length === 0) return null;
  const cardWidth = width - space.gutter * 2;
  return (
    <ScrollView
      horizontal
      pagingEnabled
      showsHorizontalScrollIndicator={false}
      onMomentumScrollEnd={(e) => setPage(Math.round(e.nativeEvent.contentOffset.x / width))}
    >
      {items.map((b) => {
        const body = pick(b.body?.text, lang);
        const kind = couponKindOf(b);
        return (
          <View key={b.id} style={[s.bannerPage, { width }]}>
            <View style={[s.banner, look.card, { width: cardWidth }]}>
              <View style={s.bannerText}>
                <Txt variant="titleSmall" weight="700">
                  {pick(b.title, lang)}
                </Txt>
                {body ? (
                  <Txt variant="small" color={light.inkSoft}>
                    {body}
                  </Txt>
                ) : null}
                {kind ? (
                  <View style={s.claim}>
                    <ClaimButton kindId={kind} />
                  </View>
                ) : null}
              </View>
              {b.image_url ? <Image source={{ uri: b.image_url }} style={s.bannerArt} contentFit="contain" /> : null}
              {items.length > 1 ? (
                <Txt variant="label" color={light.inkMuted} style={s.counter}>
                  {`${page + 1} / ${items.length}`}
                </Txt>
              ) : null}
            </View>
          </View>
        );
      })}
    </ScrollView>
  );
}

/** {brand} 소식: the latest notice and the latest cleaning tip; 전체 보기 and each line open the list (m08a). */
function News({ notice, tip }: { notice?: ContentItem; tip?: ContentItem }) {
  const { t, lang, brand } = useT();
  const router = useRouter();
  const rows = [
    ...(notice ? [{ item: notice, kind: 'notice', icon: 'news_megaphone', label: t('dhNoticeTag') }] : []),
    ...(tip ? [{ item: tip, kind: 'tip', icon: 'tip_bulb', label: t('homeNewsTip') }] : []),
  ];
  if (rows.length === 0) return null;
  return (
    <View style={s.news}>
      <View style={s.newsHead}>
        <Txt variant="titleSmall" weight="700" accessibilityRole="header">
          {t('dhHomeNews', { brand })}
        </Txt>
        <TextButton label={`${t('viewAll')} ›`} onPress={() => router.push('/content/notice')} />
      </View>
      {rows.map((r) => (
        <Pressable
          key={r.kind}
          accessibilityRole="button"
          onPress={() => router.push(`/content/${r.kind}`)}
          style={s.newsRow}
        >
          <Icon id={r.icon} size={28} />
          <View style={s.recText}>
            <Txt variant="label" weight="400" color={light.inkMuted}>
              {r.label}
            </Txt>
            <Txt>{pick(r.item.title, lang)}</Txt>
          </View>
        </Pressable>
      ))}
    </View>
  );
}

/** "12월 31일" / "Dec 31" of a date or an instant (its first ten characters). */
function monthDay(at: string, lang: Lang): string {
  const [, m, d] = at.slice(0, 10).split('-').map(Number);
  if (lang === 'ko') return `${m}월 ${d}일`;
  return new Date(Date.UTC(2000, (m ?? 1) - 1, d ?? 1)).toLocaleDateString('en-US', {
    month: 'short',
    day: 'numeric',
    timeZone: 'UTC',
  });
}

/** 내 쿠폰함 inside home: a sign-in prompt for a guest (c01a), the member's coupons (c05a, same list as 더보기 › 쿠폰). */
function CouponBox() {
  const { t, lang, won, service } = useT();
  const router = useRouter();
  const api = useApi();
  const { signedIn } = useSession();
  const coupons = useCoupons();
  const banners = useContent('banner');
  const claimable = <Claimable items={banners.data ?? []} />;
  if (!signedIn) {
    return (
      <>
        {claimable}
        <View style={s.couponGuest}>
          <Txt variant="titleSmall" weight="700">
            {t('homeCouponsGuestTitle')}
          </Txt>
          <Txt variant="small" color={light.inkSoft}>
            {t('homeCouponsGuestBody')}
          </Txt>
        </View>
        <View style={s.gutter}>
          <PrimaryButton
            label={t('homeCouponsSignIn')}
            onPress={() => void requireSignIn(router, api.session, 'account')}
          />
        </View>
      </>
    );
  }
  if (coupons.data === undefined) return <Loading error={coupons.error} onRetry={() => void coupons.refetch()} />;
  const all = coupons.data;
  const usable = all.filter((c) => couponUsable(c));
  const rest = all.filter((c) => !couponUsable(c));
  const scope = (c: Coupon) => (c.service_code ? service(c.service_code) : t('couponAnyService'));
  return (
    <>
      {claimable}
      <View style={s.couponSection}>
        <Txt variant="label" weight="400" color={light.inkMuted} style={s.couponLabel}>
          {t('homeCouponsAvailable', { count: usable.length })}
        </Txt>
        {usable.map((c) => (
          <View key={c.id} style={s.couponRow}>
            <Txt variant="titleSmall" weight="700">
              {won(c.amount)}
            </Txt>
            <Txt variant="small" color={light.inkSoft}>
              {[couponName(c.name), scope(c), t('couponUntil', { date: monthDay(c.expires_at, lang) })].join(' · ')}
            </Txt>
          </View>
        ))}
      </View>
      {rest.length > 0 ? (
        <View style={s.couponSection}>
          <Txt variant="label" weight="400" color={light.inkMuted} style={s.couponLabel}>
            {t('couponsPastTitle')}
          </Txt>
          {rest.map((c) => (
            <View key={c.id} style={s.couponRow}>
              <Txt weight="700" color={light.inkMuted}>
                {won(c.amount)}
              </Txt>
              <Txt variant="small" color={light.inkMuted}>
                {[couponName(c.name), t(c.used_booking_id ? 'couponUsed' : 'couponExpired')].join(' · ')}
              </Txt>
            </View>
          ))}
        </View>
      ) : null}
      <Txt variant="small" color={light.inkMuted} style={s.gutter}>
        {t('homeCouponsNote')}
      </Txt>
    </>
  );
}

/** 받을 수 있는 쿠폰: the shown banners that hand out a coupon (배너에서 받기), each with its 쿠폰 받기 button. */
function Claimable({ items }: { items: readonly ContentItem[] }) {
  const { t, lang } = useT();
  const rows = items.flatMap((b) => {
    const kind = couponKindOf(b);
    return kind ? [{ b, kind }] : [];
  });
  if (rows.length === 0) return null;
  return (
    <View style={s.couponSection}>
      <Txt variant="label" weight="400" color={light.inkMuted} style={s.couponLabel}>
        {t('homeCouponsClaimable')}
      </Txt>
      {rows.map(({ b, kind }) => (
        <View key={b.id} style={[s.couponRow, s.claimRow]}>
          <Txt weight="700" style={s.claimTitle}>
            {pick(b.title, lang)}
          </Txt>
          <ClaimButton kindId={kind} />
        </View>
      ))}
    </View>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  scroll: { paddingBottom: TAB_BAR_SPACE },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: space.gutter,
    paddingVertical: space.sm,
  },
  toggle: { flexDirection: 'row', backgroundColor: light.surfaceHigh, borderRadius: radii.pill, padding: 4 },
  toggleItem: {
    paddingHorizontal: 18,
    paddingVertical: space.sm,
    borderRadius: radii.pill,
    minHeight: 40,
    justifyContent: 'center',
  },
  toggleOn: { backgroundColor: light.surface },
  grid: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    paddingHorizontal: space.md,
    paddingTop: space.sm,
    paddingBottom: space.lg,
  },
  gridItem: { width: '25%' },
  gridTap: { alignItems: 'center', gap: 6, paddingVertical: space.sm, borderRadius: radii.tile },
  hot: {
    position: 'absolute',
    top: 0,
    right: 10,
    backgroundColor: light.badge,
    borderRadius: radii.pill,
    paddingHorizontal: 6,
  },
  hotText: { fontSize: 11, lineHeight: 16, fontWeight: '800' },
  center: { textAlign: 'center' },
  gutter: { paddingHorizontal: space.gutter },
  upcoming: { marginBottom: space.xl },
  card: {
    borderWidth: 1,
    borderColor: light.line,
    borderRadius: radii.card,
    paddingHorizontal: space.lg,
    paddingTop: space.lg,
    paddingBottom: 14,
    gap: space.xs,
    backgroundColor: light.surface,
  },
  cardFoot: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginTop: space.xs },
  cardService: { flexDirection: 'row', alignItems: 'center', gap: 2, flexShrink: 1 },
  rec: { paddingHorizontal: space.gutter, paddingVertical: space.xl, gap: space.xs },
  recRow: { flexDirection: 'row', alignItems: 'center', gap: 14, paddingVertical: space.sm },
  recText: { flex: 1 },
  bannerPage: { alignItems: 'center' },
  banner: {
    minHeight: 104,
    borderRadius: radii.card,
    backgroundColor: light.surfaceHigh,
    padding: space.xl,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
  },
  bannerText: { flex: 1, gap: space.xs },
  bannerArt: { width: 72, height: 72 },
  claim: { alignSelf: 'flex-start', paddingTop: space.xs },
  claimRow: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  claimTitle: { flex: 1 },
  counter: { position: 'absolute', right: space.md, bottom: 10, fontSize: 12 },
  news: { paddingHorizontal: space.gutter, paddingVertical: space.xl, gap: space.sm },
  newsHead: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  newsRow: { flexDirection: 'row', alignItems: 'center', gap: space.md, paddingVertical: space.xs, minHeight: 44 },
  couponGuest: { paddingHorizontal: space.gutter, paddingTop: 28, paddingBottom: space.xl, gap: space.xs },
  couponSection: { paddingHorizontal: space.gutter, paddingTop: space.md, paddingBottom: space.xl },
  couponLabel: { paddingBottom: space.xs },
  couponRow: { paddingVertical: space.md, borderBottomWidth: 1, borderBottomColor: light.line },
});

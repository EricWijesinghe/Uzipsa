import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Image } from 'expo-image';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Pressable, RefreshControl, ScrollView, StyleSheet, View, useWindowDimensions } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { useApi } from '@uzipsa/api';
import { dDay, groupTitle, isActive, serviceIcon, v1Stage, type ServiceGroup } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Hairline, Icon, ListRow, TextButton, Txt, light, radii, space } from '@uzipsa/ui';

import {
  pick,
  pickServiceCode,
  useBookings,
  useContent,
  useServiceGroups,
  useServices,
  type ContentItem,
} from '../../src/api';
import { bookingPath, whenLabel } from '../../src/flow';
import { HomeReviews } from '../../src/home-reviews';
import { requireSignIn } from '../../src/sign-in';

type View_ = 'all' | 'pick';

/** Home (c01): 전체 / {brand} PICK toggle and bell, service groups, banners, news. */
export default function Home() {
  const { t, brand } = useT();
  const router = useRouter();
  const api = useApi();
  const [view, setView] = useState<View_>('all');
  const groups = useServiceGroups();
  const banners = useContent('banner');
  const notices = useContent('notice');
  const tips = useContent('tip');
  const items = banners.data ?? [];
  const refreshing = groups.isRefetching || banners.isRefetching || notices.isRefetching;
  const refresh = () => {
    void groups.refetch();
    void banners.refetch();
    void notices.refetch();
    void tips.refetch();
  };

  return (
    <SafeAreaView edges={['top']} style={s.screen}>
      <View style={s.header}>
        <View style={s.toggle} accessibilityRole="tablist">
          {(['all', 'pick'] as const).map((v) => (
            <Pressable
              key={v}
              accessibilityRole="tab"
              accessibilityState={{ selected: view === v }}
              onPress={() => setView(v)}
              style={[s.toggleItem, view === v ? s.toggleOn : null]}
            >
              <Txt variant="body" weight={view === v ? '700' : '500'} color={view === v ? light.ink : light.inkMuted}>
                {v === 'all' ? t('dhHomeAll') : t('dhHomePick', { brand })}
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
      <ScrollView refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}>
        {view === 'all' ? (
          <>
            {groups.isError ? (
              <View style={s.failed} accessibilityLiveRegion="polite">
                <Txt color={light.inkMuted}>{t('errorGeneric')}</Txt>
                <TextButton label={t('retry')} onPress={() => void groups.refetch()} />
              </View>
            ) : (
              <GroupGrid groups={groups.data ?? []} />
            )}
            <Upcoming />
            <View style={s.gutter}>
              <Hairline />
            </View>
            <Recommended picks={items.filter((b) => pickServiceCode(b) !== null)} />
            <Banners items={items.filter((b) => pickServiceCode(b) === null)} />
            <HomeReviews />
            <News
              title={t('dhHomeNews', { brand })}
              items={[...(notices.data ?? []).slice(0, 1), ...(tips.data ?? []).slice(0, 1)]}
            />
          </>
        ) : (
          <PickList />
        )}
      </ScrollView>
    </SafeAreaView>
  );
}

function GroupGrid({ groups }: { groups: readonly ServiceGroup[] }) {
  const router = useRouter();
  const { t, lang } = useT();
  const open = (g: ServiceGroup) => {
    const only = g.services.length === 1 ? g.services[0] : undefined;
    if (g.chooser === 'direct' && only) router.push(`/service/${only}`);
    else if (g.chooser === 'move') router.push({ pathname: '/move', params: { group: g.code } });
    else router.push(`/group/${g.code}`);
  };
  return (
    <View style={s.grid}>
      {groups.map((g) => (
        <Pressable key={g.code} accessibilityRole="button" onPress={() => open(g)} style={s.gridItem}>
          <View style={s.tile}>
            <Icon id={g.icon} size={40} />
            {g.badge ? (
              <View style={s.hot}>
                <Txt variant="label" color="#FFFFFF" style={s.hotText}>
                  {g.badge === 'HOT' ? t('dhBadgeHot') : t('dhBadgeNew')}
                </Txt>
              </View>
            ) : null}
          </View>
          <Txt variant="small" style={s.center} numberOfLines={2}>
            {groupTitle(g, lang)}
          </Txt>
        </Pressable>
      ))}
    </View>
  );
}

/**
 * The next open booking (c05): an unpaid request reads 상담 중인 요청 with the wished day; a paid one 다가오는 예약 · D-n.
 */
function Upcoming() {
  const router = useRouter();
  const { t, lang, service } = useT();
  const next = (useBookings().data ?? [])
    .filter(isActive)
    .sort((a, b) => a.visit_date.localeCompare(b.visit_date) || a.start_hour - b.start_hour)[0];
  if (!next) return null;
  const paid = v1Stage(next) === 'paid';
  const days = dDay(next.visit_date);
  return (
    <View style={s.gutter}>
      <ListRow
        leading={<Icon id={`svc_${next.service_code}`} size={36} />}
        title={paid ? `${t('homeUpcoming')} · ${t('dDay', { days: Math.max(0, days) })}` : t('homeRequestWaiting')}
        subtitle={`${service(next.service_code)} · ${whenLabel(next, t, lang)}`}
        onPress={() => router.push(bookingPath(next))}
      />
    </View>
  );
}

/**
 * 추천 서비스: the first console pick whose service is in the catalogue.
 * shortcut: personalised /feed cards are left out until the feed screen is ported (M6); picks cover Version 1.
 */
function Recommended({ picks }: { picks: readonly ContentItem[] }) {
  const router = useRouter();
  const { t, lang, service } = useT();
  const services = useServices().data ?? [];
  const top = picks
    .map((p) => ({ p, sv: services.find((x) => x.code === pickServiceCode(p)) }))
    .find((r) => r.sv !== undefined);
  if (!top?.sv) return null;
  const { p, sv } = top;
  const body = pick(p.body?.text, lang) || service(sv.code);
  return (
    <View style={s.rec}>
      <Txt variant="title" accessibilityRole="header">
        {t('dhHomeRecommended')}
      </Txt>
      <Pressable accessibilityRole="button" onPress={() => router.push(`/service/${sv.code}`)} style={s.recRow}>
        <View style={s.recDisc}>
          <Icon id={serviceIcon(sv)} size={60} />
        </View>
        <View style={s.recText}>
          <Txt variant="title">{pick(p.title, lang)}</Txt>
          <View style={s.recBody}>
            <Txt color={light.inkSoft} style={s.recBodyText}>
              {body}
            </Txt>
            <MaterialIcons name="chevron-right" size={20} color={light.inkMuted} />
          </View>
        </View>
      </Pressable>
    </View>
  );
}

/** Banner carousel with a page counter; it stays out when there are none or the list failed. */
function Banners({ items }: { items: readonly ContentItem[] }) {
  const { lang } = useT();
  const { width } = useWindowDimensions();
  const [page, setPage] = useState(0);
  if (items.length === 0) return null;
  const cardWidth = width - space.gutter * 2;
  return (
    <View style={s.band}>
      <ScrollView
        horizontal
        pagingEnabled
        showsHorizontalScrollIndicator={false}
        onMomentumScrollEnd={(e) => setPage(Math.round(e.nativeEvent.contentOffset.x / width))}
      >
        {items.map((b) => (
          <View key={b.id} style={[s.bannerPage, { width }]}>
            <View style={[s.banner, { width: cardWidth }]}>
              <Txt variant="title" style={s.bannerTitle}>
                {pick(b.title, lang)}
              </Txt>
              {b.image_url ? <Image source={{ uri: b.image_url }} style={s.bannerArt} contentFit="contain" /> : null}
              <View style={s.counter}>
                <Txt variant="label">{`${page + 1}/${items.length}`}</Txt>
              </View>
            </View>
          </View>
        ))}
      </ScrollView>
    </View>
  );
}

/** 소식 (c26): the latest notice and cleaning tip, each with its kind above the title; 전체 보기 opens the notices. */
function News({ title, items }: { title: string; items: readonly ContentItem[] }) {
  const { t, lang } = useT();
  const router = useRouter();
  if (items.length === 0) return null;
  return (
    <View style={s.news}>
      <View style={s.newsHead}>
        <Txt variant="titleSmall" weight="700" accessibilityRole="header">
          {title}
        </Txt>
        <Pressable accessibilityRole="link" hitSlop={12} onPress={() => router.push('/content/notice')}>
          <Txt variant="label" color={light.brand}>
            {t('homeNewsAll')}
          </Txt>
        </Pressable>
      </View>
      {items.map((n) => (
        <View key={n.id} style={s.newsRow}>
          <Icon id={n.kind === 'tip' ? 'tip_bulb' : 'news_megaphone'} size={28} />
          <View style={s.newsText}>
            <Txt variant="small" color={light.inkMuted}>
              {n.kind === 'tip' ? t('homeNewsTip') : t('homeNewsNotice')}
            </Txt>
            <Txt>{pick(n.title, lang)}</Txt>
          </View>
        </View>
      ))}
    </View>
  );
}

/** PICK view: every service, straight to its detail. */
function PickList() {
  const router = useRouter();
  const { service } = useT();
  const services = useServices();
  return (
    <View style={s.section}>
      {(services.data ?? []).map((sv) => (
        <ListRow
          key={sv.code}
          leading={<Icon id={serviceIcon(sv)} size={36} />}
          title={service(sv.code)}
          onPress={() => router.push(`/service/${sv.code}`)}
        />
      ))}
    </View>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  failed: { alignItems: 'center', gap: space.sm, padding: space.xl },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: space.gutter,
    paddingVertical: space.sm,
  },
  toggle: { flexDirection: 'row', backgroundColor: light.surfaceHigh, borderRadius: radii.pill, padding: 4 },
  toggleItem: { paddingHorizontal: space.xl, paddingVertical: space.sm, borderRadius: radii.pill, minHeight: 40 },
  toggleOn: { backgroundColor: light.surface },
  grid: { flexDirection: 'row', flexWrap: 'wrap', paddingHorizontal: space.md, paddingVertical: space.md },
  gridItem: { width: '25%', alignItems: 'center', gap: space.sm, paddingVertical: space.sm },
  tile: {
    width: 60,
    height: 60,
    borderRadius: radii.tile,
    backgroundColor: light.surfaceHigh,
    alignItems: 'center',
    justifyContent: 'center',
  },
  hot: {
    position: 'absolute',
    top: -8,
    right: -10,
    backgroundColor: light.badge,
    borderRadius: radii.pill,
    paddingHorizontal: 6,
  },
  hotText: { fontSize: 11, lineHeight: 16, fontWeight: '800' },
  center: { textAlign: 'center' },
  gutter: { paddingHorizontal: space.gutter },
  band: { backgroundColor: light.canvas, paddingVertical: space.xl, marginTop: space.lg },
  bannerPage: { alignItems: 'center' },
  banner: {
    minHeight: 120,
    borderRadius: radii.card,
    backgroundColor: light.primaryTint,
    padding: space.xl,
    flexDirection: 'row',
    alignItems: 'center',
  },
  bannerTitle: { flex: 1 },
  bannerArt: { width: 96, height: 72 },
  counter: {
    position: 'absolute',
    right: space.md,
    bottom: space.md,
    backgroundColor: light.surface,
    borderRadius: radii.pill,
    paddingHorizontal: space.sm,
  },
  section: { paddingVertical: space.lg, gap: space.sm },
  news: {
    paddingVertical: space.xl,
    paddingHorizontal: space.gutter,
    gap: space.sm,
    borderTopWidth: 1,
    borderTopColor: light.line,
  },
  newsHead: { flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between' },
  newsRow: { flexDirection: 'row', alignItems: 'center', gap: space.md, paddingVertical: space.xs },
  newsText: { flex: 1 },
  rec: { paddingHorizontal: space.gutter, paddingTop: space.xl, gap: space.sm },
  recRow: { flexDirection: 'row', alignItems: 'center', gap: space.sm },
  recDisc: {
    width: 104,
    height: 104,
    borderRadius: radii.pill,
    backgroundColor: light.primaryTint,
    alignItems: 'center',
    justifyContent: 'center',
  },
  recText: { flex: 1, gap: space.xs },
  recBody: { flexDirection: 'row', alignItems: 'center' },
  recBodyText: { flex: 1 },
});

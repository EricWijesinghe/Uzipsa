// 홈: the owner's summary dashboard, the first menu row and where signing in lands (unless 운영 규칙 says 상담함). One
// call (GET /v1/admin/dashboard?view=home); every card opens the screen behind it, already filtered. Consultants see
// the operations; money and the system strip come only to admins (the server sends them null otherwise).

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Redirect, router } from 'expo-router';
import type { ReactNode } from 'react';
import { Pressable, StyleSheet, View, type ViewStyle } from 'react-native';

import {
  adminFeatures,
  getDashboardHome,
  useSession,
  type Dashboard,
  type DashboardHome,
  type HomeHealth,
} from '@uzipsa/api';
import { addDays, dateLabel, hourLabel } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { ErrorRetry, StatusPill, Txt, light, radii, readableOn, space, useFill, MIN_TOUCH } from '@uzipsa/ui';
import { alpha, LiquidBody, useGlass, useHover, type LiquidTone } from '@uzipsa/ui/src/glass';

import { Card, Screen, auditStamp, useAdmin, useWide } from '../kit';
import { homeOff, isAdmin } from '../nav';
import { Figures } from './home-figures';

const MAX_DAY_ROWS = 4;

export default function HomeScreen() {
  const { t, error } = useT();
  const wide = useWide();
  const { role } = useSession();
  const q = useAdmin(['dashboard', 'home'], getDashboardHome);
  const features = useAdmin(['features'], adminFeatures).data?.features;
  if (homeOff(q.data?.console_home)) return <Redirect href="/inbox" />;
  if (q.isError)
    return <ErrorRetry message={error(q.error)} retryLabel={t('retry')} onRetry={() => void q.refetch()} />;
  const d = q.data;
  const home = d?.home;
  if (!d || !home) return <Skeleton wide={wide} />;
  const admin = isAdmin(role);
  const left = (
    <>
      <Queue d={d} home={home} admin={admin} teamApp={features?.team_app === true} />
      <Figures home={home} />
    </>
  );
  const right = (
    <>
      <Upcoming home={home} />
      <Reviews home={home} average={d.average_rating ?? null} />
    </>
  );
  return (
    <Screen max={1200}>
      {home.health ? <Health h={home.health} /> : null}
      <Actions admin={admin} phoneOrders={features?.phone_orders === true} />
      {wide ? (
        <View style={s.columns}>
          <View style={s.main}>{left}</View>
          <View style={s.side}>{right}</View>
        </View>
      ) : (
        <>
          {left}
          {right}
        </>
      )}
    </Screen>
  );
}

/** A row that opens `href`: label, value and a chevron, at least a finger tall. */
function LinkRow({ label, value, href, note }: { label: string; value: string; href: string; note?: ReactNode }) {
  return (
    <Pressable
      accessibilityRole="link"
      accessibilityLabel={`${label}, ${value}`}
      onPress={() => router.push(href)}
      style={({ hovered }) => [s.row, hovered ? s.hover : null]}
    >
      <View style={s.grow}>
        <Txt numberOfLines={1}>{label}</Txt>
        {note}
      </View>
      <Txt weight="700">{value}</Txt>
      <MaterialIcons name="chevron-right" size={20} color={light.inkMuted} />
    </Pressable>
  );
}

function Queue({ d, home, admin, teamApp }: { d: Dashboard; home: DashboardHome; admin: boolean; teamApp: boolean }) {
  const { t } = useT();
  const n = (v: number) => t('hmCount', { n: v });
  const soon = home.upcoming.filter((v) => v.visit_date <= addDays(home.today, 1));
  const rows = [
    { key: 'replies', label: t('hmQReplies'), count: d.unread_threads, href: '/inbox' },
    { key: 'requested', label: t('hmQRequested'), count: home.queue.requested, href: '/schedule?stage=requested' },
    { key: 'visits', label: t('hmQVisits'), count: soon.length, href: '/schedule?stage=paid' },
    {
      key: 'refunds',
      label: t('hmQRefunds'),
      count: admin ? home.queue.refund_requests : 0,
      // Refund requests are approved in the booking: the oldest one waiting.
      href: `/schedule?booking=${encodeURIComponent(home.queue.refund_request_booking ?? '')}`,
    },
    { key: 'unassigned', label: t('hmQUnassigned'), count: teamApp ? (d.unassigned ?? 0) : 0, href: '/assign' },
    { key: 'dead', label: t('hmQDead'), count: home.queue.dead_letters, href: admin ? '/settings' : '/ops' },
  ].filter((r) => r.count > 0);
  return (
    <Card title={t('hmQueue')}>
      {rows.length === 0 ? <Txt color={light.inkMuted}>{t('hmQEmpty')}</Txt> : null}
      {rows.map((r) => (
        <LinkRow
          key={r.key}
          label={r.label}
          value={n(r.count)}
          href={r.href}
          note={
            r.key === 'requested' && home.queue.requested_due_soon > 0 ? (
              <StatusPill tone="cancelled" label={t('hmQDueSoon', { n: home.queue.requested_due_soon })} />
            ) : r.key === 'dead' ? (
              <Txt variant="small" color={light.brand}>
                {t('hmQResend')}
              </Txt>
            ) : r.key === 'visits' ? (
              <VisitLines visits={soon.slice(0, MAX_DAY_ROWS)} today={home.today} />
            ) : null
          }
        />
      ))}
    </Card>
  );
}

function VisitLines({ visits, today }: { visits: DashboardHome['upcoming']; today: string }) {
  const { t, lang, service } = useT();
  return (
    <>
      {visits.map((v) => (
        <Txt key={v.id} variant="small" color={light.inkMuted} numberOfLines={1}>
          {`${t(v.visit_date === today ? 'hmToday' : 'hmTomorrow')} ${hourLabel(v.start_hour, lang)} · ${service(v.service_code)}`}
        </Txt>
      ))}
    </>
  );
}

/** The next 7 days by day: a count per day and the first visits of each. */
function Upcoming({ home }: { home: DashboardHome }) {
  const { t, lang, service } = useT();
  const days = Array.from({ length: 7 }, (_, i) => addDays(home.today, i));
  const byDay = days.map((day) => ({ day, visits: home.upcoming.filter((v) => v.visit_date === day) }));
  return (
    <Card title={t('hmSchedule')}>
      {home.upcoming.length === 0 ? <Txt color={light.inkMuted}>{t('hmNoVisits')}</Txt> : null}
      {byDay
        .filter((g) => g.visits.length > 0)
        .map((g) => (
          <View key={g.day} style={s.day}>
            <LinkRow
              label={dateLabel(g.day, lang)}
              value={t('hmCount', { n: g.visits.length })}
              href={`/schedule?day=${g.day}`}
            />
            {g.visits.slice(0, MAX_DAY_ROWS).map((v) => (
              <Pressable
                key={v.id}
                accessibilityRole="link"
                accessibilityLabel={`${hourLabel(v.start_hour, lang)} ${service(v.service_code)} ${v.number}`}
                onPress={() => router.push(`/schedule?booking=${encodeURIComponent(v.id)}`)}
                style={({ hovered }) => [s.visit, hovered ? s.hover : null]}
              >
                <Txt variant="small" color={light.inkSoft} numberOfLines={1}>
                  {`${hourLabel(v.start_hour, lang)} · ${service(v.service_code)} · ${v.number}${v.team_name ? ` · ${v.team_name}` : ''}`}
                </Txt>
              </Pressable>
            ))}
            {g.visits.length > MAX_DAY_ROWS ? (
              <Txt variant="small" color={light.inkMuted} style={s.visit}>
                {t('hmMore', { n: g.visits.length - MAX_DAY_ROWS })}
              </Txt>
            ) : null}
          </View>
        ))}
    </Card>
  );
}

function Reviews({ home, average }: { home: DashboardHome; average: number | null }) {
  const { t, lang, service } = useT();
  return (
    <Card title={t('hmReviews')}>
      {average !== null && home.review_count > 0 ? (
        <Txt weight="600">{t('hmAvgRating', { rating: average.toFixed(1), count: home.review_count })}</Txt>
      ) : null}
      {home.reviews.length === 0 ? <Txt color={light.inkMuted}>{t('hmNoReviews')}</Txt> : null}
      {home.reviews.map((r) => (
        <Pressable
          key={r.booking_id}
          accessibilityRole="link"
          accessibilityLabel={`${t('hmStars', { n: r.rating })}, ${r.body}`}
          onPress={() => router.push(`/schedule?booking=${encodeURIComponent(r.booking_id)}`)}
          style={({ hovered }) => [s.review, hovered ? s.hover : null]}
        >
          <Txt color={light.brand} accessibilityLabel={t('hmStars', { n: r.rating })}>
            {'★'.repeat(r.rating) + '☆'.repeat(5 - r.rating)}
          </Txt>
          {r.body ? <Txt numberOfLines={2}>{r.body}</Txt> : null}
          <Txt variant="small" color={light.inkMuted}>
            {`${service(r.service_code)} · ${auditStamp(r.created_at, lang)}`}
          </Txt>
        </Pressable>
      ))}
    </Card>
  );
}

/** Admins: Toss mode, Solapi, the last backup and the server version, each opening the screen that fixes it. */
function Health({ h }: { h: HomeHealth }) {
  const { t, lang, won } = useT();
  const smsFailing =
    h.sms_last_fail_at !== null && (h.sms_last_ok_at === null || h.sms_last_fail_at > h.sms_last_ok_at);
  const sms = !h.sms_configured
    ? t('hmOff')
    : `${t(smsFailing ? 'hmSmsFail' : 'hmSmsOk')}${typeof h.sms_balance === 'number' ? ` · ${t('hmSmsBalance', { amount: won(h.sms_balance) })}` : ''}`;
  const items = [
    {
      label: t('hmToss'),
      value: h.toss === 'live' ? t('hmTossLive') : h.toss === 'test' ? t('hmTossTest') : t('hmOff'),
      warn: h.toss !== 'live',
      href: '/settings',
    },
    { label: t('hmSms'), value: sms, warn: !h.sms_configured || smsFailing, href: '/settings' },
    {
      label: t('hmBackup'),
      value: h.backup_at ? auditStamp(h.backup_at, lang) : t('hmBackupNever'),
      warn: !h.backup_at || h.backup_ok === false,
      href: '/ops',
    },
    { label: t('hmVersion'), value: h.version, warn: false, href: '/ops' },
  ];
  const glass = useGlass().tier !== 'S';
  return (
    <View style={s.strip} accessibilityRole="summary" accessibilityLabel={t('hmHealth')}>
      {items.map((i) => {
        const hue = i.warn ? light.danger : light.fill;
        return (
          <Chip key={i.label} label={`${i.label}, ${i.value}`} href={i.href} box={s.chipBox} solid={s.chip}>
            <View style={[s.dot, { backgroundColor: hue }, glass ? { boxShadow: dotGlow(hue) } : null]} />
            {/* inkMuted is not a glass text colour: inkSoft on glass. */}
            <Txt variant="small" color={glass ? light.inkSoft : light.inkMuted}>
              {i.label}
            </Txt>
            <Txt variant="small" weight="600" numberOfLines={1}>
              {i.value}
            </Txt>
          </Chip>
        );
      })}
    </View>
  );
}

function Actions({ admin, phoneOrders }: { admin: boolean; phoneOrders: boolean }) {
  const { t } = useT();
  const items = [
    phoneOrders ? { label: t('hmAPhone'), href: '/phone-orders', icon: 'call' as const } : null,
    { label: t('hmACoupon'), href: '/marketing', icon: 'local-offer' as const },
    admin ? { label: t('hmABanner'), href: '/banners', icon: 'view-carousel' as const } : null,
    { label: t('hmAPrices'), href: '/pricing', icon: 'sell' as const },
  ].filter((i) => i !== null);
  const glass = useGlass().tier !== 'S';
  const { fill } = useFill();
  return (
    <View style={s.actions} accessibilityLabel={t('hmActions')}>
      {items.map((i, at) => {
        // On glass the first action is the page's one primary button; the rest are clear glass with ink labels
        // (brand text stays on opaque surfaces).
        const tone: LiquidTone = at === 0 ? 'primary' : 'clear';
        const ink = !glass ? light.brand : tone === 'primary' ? readableOn(fill) : light.ink;
        return (
          <Chip key={i.href} label={i.label} href={i.href} box={s.actionBox} solid={s.action} tone={tone}>
            <MaterialIcons name={i.icon} size={18} color={glass && tone === 'primary' ? ink : light.brand} />
            <Txt variant="label" color={ink}>
              {i.label}
            </Txt>
          </Chip>
        );
      })}
    </View>
  );
}

/** A coloured dot that glows its colour, on glass. */
const dotGlow = (hue: string) => `0 0 0 2px ${alpha(hue, 0.16)}, 0 0 8px 1px ${alpha(hue, 0.55)}`;

/**
 * A link pill laid out by `box`: the `solid` look on tier S, otherwise a liquid glass capsule (clear, or tinted for `tone`) that lifts
 * on hover and sinks on press.
 */
function Chip({
  label,
  href,
  box,
  solid,
  tone = 'clear',
  children,
}: {
  label: string;
  href: string;
  box: ViewStyle;
  solid: ViewStyle;
  tone?: LiquidTone;
  children: ReactNode;
}) {
  const { tier } = useGlass();
  const hover = useHover();
  return (
    <Pressable
      accessibilityRole="link"
      accessibilityLabel={label}
      onPress={() => router.push(href)}
      onHoverIn={hover.onHoverIn}
      onHoverOut={hover.onHoverOut}
      style={tier === 'S' ? ({ hovered }) => [box, solid, hovered ? s.hover : null] : null}
    >
      {({ pressed }) =>
        tier === 'S' ? (
          children
        ) : (
          <LiquidBody tone={tone} pressed={pressed} hovered={hover.hovered} style={box}>
            {children}
          </LiquidBody>
        )
      }
    </Pressable>
  );
}

/** Grey blocks in the shape of the page while the first answer is on its way. */
function Skeleton({ wide }: { wide: boolean }) {
  const { t } = useT();
  const block = (h: number, key: string) => <View key={key} style={[s.skel, { height: h }]} />;
  return (
    <Screen max={1200}>
      <View
        accessible
        accessibilityRole="progressbar"
        accessibilityLabel={t('loading')}
        style={wide ? s.columns : null}
      >
        <View style={s.main}>{[block(160, 'q'), block(260, 'f')]}</View>
        <View style={s.side}>{[block(200, 's'), block(140, 'r')]}</View>
      </View>
    </Screen>
  );
}

const s = StyleSheet.create({
  columns: { flexDirection: 'row', alignItems: 'flex-start', gap: space.lg },
  main: { flex: 3, gap: space.lg, minWidth: 0 },
  side: { flex: 2, gap: space.lg, minWidth: 0 },
  grow: { flex: 1, gap: 2, minWidth: 0 },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    minHeight: MIN_TOUCH,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  hover: { backgroundColor: light.surfaceHigh },
  day: { gap: 2 },
  visit: { minHeight: MIN_TOUCH, justifyContent: 'center', paddingLeft: space.md },
  review: {
    gap: 2,
    paddingVertical: space.sm,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  strip: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  chipBox: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.xs,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.md,
  },
  chip: {
    borderRadius: radii.pill,
    borderWidth: StyleSheet.hairlineWidth,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  dot: { width: 8, height: 8, borderRadius: 4 },
  actions: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  actionBox: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.xs,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.lg,
  },
  action: { borderRadius: radii.pill, backgroundColor: light.primaryTint },
  skel: { borderRadius: radii.card, backgroundColor: light.surfaceHigh, marginBottom: space.lg },
});

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Link, Redirect, Slot, useGlobalSearchParams } from 'expo-router';
import { useEffect, useRef, useState, type ComponentRef } from 'react';
import {
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  Switch,
  View,
  useWindowDimensions,
  type ViewStyle,
} from 'react-native';

import { adminFeatures, getDashboard, logout, useApi, useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Hairline, Icon, MIN_TOUCH, Txt, light, radii, space } from '@uzipsa/ui';
import {
  duration,
  easing,
  GlassButton,
  GlassHeader,
  GlassSheet,
  GlassTabBar,
  phaseOpacity,
  transition,
  useGlass,
  usePresence,
} from '@uzipsa/ui/src/glass';

import { BrandMark, setConsoleLang } from '../../src/brand';
import { NAV_ON_TEXT, openLegacyConsole, useAdmin, WIDE } from '../../src/kit';
import { findSection, groupsFor, type ConsoleSection } from '../../src/nav';

const RAIL = 248;
// The top bar's own height: the menu button plus its hairline.
const TOP_BAR = MIN_TOUCH + 1;
// Headings take 32 of the rail; the 더보기 button is 44 tall with negative margins, so it keeps that spacing. Not
// hitSlop: the web console ignores it.
const GROUP_HEAD = 32;

/**
 * The rail and the top bar swap at the WIDE breakpoint: each grows or shrinks its own size while it fades, so the
 * page beside it moves with it instead of snapping (spec §9, P37). Already there on the first render: no entrance.
 */
function useSlot(on: boolean, side: 'width' | 'height', size: number) {
  const { reduceMotion } = useGlass();
  const ms = reduceMotion ? duration.reduced : duration.medium;
  const { mounted, phase } = usePresence(on, ms, false);
  const closing = phase === 'exiting';
  const style: ViewStyle = {
    [side]: phase === 'shown' ? size : 0,
    opacity: phaseOpacity(phase),
    overflow: 'hidden',
    ...transition([side, 'opacity'], ms, easing.move),
  };
  const hidden = {
    pointerEvents: closing ? ('none' as const) : ('auto' as const),
    accessibilityElementsHidden: closing,
    importantForAccessibility: closing ? ('no-hide-descendants' as const) : ('auto' as const),
  };
  return { mounted, style, hidden };
}

/** Signed-in shell: sidebar (wide) or drawer (narrow) around the current section. */
export default function ConsoleLayout() {
  const { signedIn } = useSession();
  const { width } = useWindowDimensions();
  const [drawer, setDrawer] = useState(false);
  const { t } = useT();
  const { role } = useSession();
  const { section } = useGlobalSearchParams<{ section?: string }>();
  const switches = useAdmin(['features'], adminFeatures, signedIn).data;
  const current = findSection(section, role, switches?.features, switches?.viewer_is_developer === true);
  const wide = width >= WIDE;
  const rail = useSlot(wide, 'width', RAIL);
  const bar = useSlot(!wide, 'height', TOP_BAR);
  if (!signedIn) return <Redirect href="/login" />;
  return (
    <View style={s.root}>
      {rail.mounted ? (
        <View style={rail.style} {...rail.hidden}>
          <Sidebar />
        </View>
      ) : null}
      <View style={s.main}>
        {bar.mounted ? (
          <View style={bar.style} {...bar.hidden}>
            <GlassHeader style={s.topBar}>
              <GlassButton accessibilityLabel={t('navGroupMain')} onPress={() => setDrawer(true)}>
                <MaterialIcons name="menu" size={24} color={light.ink} />
              </GlassButton>
              {current ? (
                <Txt variant="titleSmall" weight="700" accessibilityRole="header" numberOfLines={1} style={s.topTitle}>
                  {t(current.label)}
                </Txt>
              ) : null}
            </GlassHeader>
          </View>
        ) : null}
        <Slot />
      </View>
      {/* Mounted while closed so it can slide out; widening the window closes it. */}
      <GlassSheet visible={!wide && drawer} side="left" closeLabel={t('navCloseMenu')} onClose={() => setDrawer(false)}>
        <Sidebar onNavigate={() => setDrawer(false)} />
      </GlassSheet>
    </View>
  );
}

function Sidebar({ onNavigate }: { onNavigate?: () => void }) {
  const { t, brand, lang } = useT();
  const api = useApi();
  const { role } = useSession();
  const { section } = useGlobalSearchParams<{ section?: string }>();
  // Rows behind a switch stay out until the switches load and say it is on.
  const switches = useAdmin(['features'], adminFeatures).data;
  const groups = groupsFor(role, switches?.features, switches?.viewer_is_developer === true);
  // 상담함's red badge: refetched with every realtime event like the other admin queries.
  const dashboard = useAdmin(['dashboard'], getDashboard);
  const unread = dashboard.data?.unread_threads ?? 0;
  const inMore = groups.some((g) => g.collapsible && g.sections.some((sct) => sct.slug === section));
  // Folded or open as the user left it; until they choose, it follows the route (a 더보기 route shows its row).
  const [moreChoice, setMoreChoice] = useState<boolean | null>(null);
  const moreOpen = moreChoice ?? inMore;
  const glass = useGlass();

  return (
    <GlassTabBar edge="right" style={s.rail}>
      <View style={s.brandRow}>
        <BrandMark size={32} />
        <View style={s.brandText}>
          {/* The brand is a name: a browser translator must not turn 우집사 into "Butler". */}
          <Txt variant="titleSmall" weight="700" numberOfLines={1} {...{ translate: 'no' }}>
            {brand}
          </Txt>
          <Txt variant="small" color={light.inkSoft} numberOfLines={1}>
            {t('cTitle')}
          </Txt>
        </View>
      </View>
      <Hairline />
      <ScrollView contentContainerStyle={s.railBody}>
        {groups.map((g) => {
          const open = !g.collapsible || moreOpen;
          return (
            <View key={g.label} style={s.group}>
              {g.collapsible ? (
                <Pressable
                  accessibilityRole="button"
                  accessibilityState={{ expanded: open }}
                  onPress={() => setMoreChoice(!moreOpen)}
                  style={[s.groupHead, s.groupHit]}
                >
                  <Txt variant="label" color={light.inkSoft}>
                    {t(g.label)}
                  </Txt>
                  <MaterialIcons name={open ? 'expand-less' : 'expand-more'} size={20} color={light.inkSoft} />
                </Pressable>
              ) : (
                <Txt variant="label" color={light.inkSoft} style={s.groupHead}>
                  {t(g.label)}
                </Txt>
              )}
              {open
                ? g.sections.map((sct) => (
                    <NavRow
                      key={sct.slug}
                      section={sct}
                      selected={sct.slug === section}
                      onNavigate={onNavigate}
                      badge={sct.slug === 'inbox' ? unread : 0}
                    />
                  ))
                : null}
            </View>
          );
        })}
      </ScrollView>
      <Hairline />
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={t('moreLanguage')}
        onPress={() => setConsoleLang(lang === 'ko' ? 'en' : 'ko')}
        style={s.footerRow}
      >
        <MaterialIcons name="translate" size={20} color={light.inkSoft} />
        {/* Each language named in itself, so either reader finds the way back. */}
        <Txt color={light.inkSoft}>{lang === 'ko' ? 'English' : '한국어'}</Txt>
      </Pressable>
      {switches?.features?.legacy_admin_off === true ? null : (
        <Pressable accessibilityRole="link" onPress={openLegacyConsole} style={s.footerRow}>
          <MaterialIcons name="open-in-new" size={20} color={light.inkSoft} />
          <Txt color={light.inkSoft}>{t('legacyConsole')}</Txt>
        </Pressable>
      )}
      {/* The whole row is the switch: a full-size target and one tab stop; the Switch only shows the state. */}
      <Pressable
        accessibilityRole="switch"
        accessibilityState={{ checked: glass.solid }}
        accessibilityLabel={t('cGlassOff')}
        onPress={() => glass.setSolid(!glass.solid)}
        style={s.footerRow}
      >
        <MaterialIcons name="blur-off" size={20} color={light.inkSoft} />
        <Txt color={light.inkSoft} style={s.navLabel}>
          {t('cGlassOff')}
        </Txt>
        <Switch
          value={glass.solid}
          disabled
          pointerEvents="none"
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
          trackColor={{ false: light.line, true: light.brand }}
          thumbColor={light.surface}
          // react-native-web greys a disabled thumb unless its colour is given.
          {...{ activeThumbColor: light.surface }}
        />
      </Pressable>
      <Pressable accessibilityRole="button" onPress={() => void logout(api)} style={s.footerRow}>
        <MaterialIcons name="logout" size={20} color={light.inkSoft} />
        <Txt color={light.inkSoft}>{t('logout')}</Txt>
      </Pressable>
    </GlassTabBar>
  );
}

function NavRow({
  section,
  selected,
  onNavigate,
  badge,
}: {
  section: ConsoleSection;
  selected: boolean;
  onNavigate?: () => void;
  badge: number;
}) {
  const { t } = useT();
  const [hovered, setHovered] = useState(false);
  const box = useRef<ComponentRef<typeof View>>(null);
  // The rail scrolls: a selected row below the fold (설정, 활동 기록 …) is brought into view.
  useEffect(() => {
    if (selected && Platform.OS === 'web') {
      (box.current as unknown as HTMLElement | null)?.scrollIntoView?.({ block: 'nearest' });
    }
  }, [selected]);
  // Link asChild hands its child one flattened style object: a style function would be dropped, so hover is state.
  const style = StyleSheet.flatten([s.navRow, selected ? s.navOn : hovered ? s.navHover : null, NAV_FADE]);
  return (
    <View ref={box}>
      <Link href={`/${section.slug}`} asChild onPress={onNavigate}>
        <Pressable
          accessibilityRole="link"
          accessibilityState={{ selected }}
          {...{ 'aria-current': selected ? 'page' : undefined }}
          onHoverIn={() => setHovered(true)}
          onHoverOut={() => setHovered(false)}
          style={style}
        >
          <Icon id={section.icon} size={22} />
          <Txt weight={selected ? '700' : '400'} color={selected ? NAV_ON_TEXT : light.ink} style={s.navLabel}>
            {t(section.label)}
          </Txt>
          {badge > 0 ? (
            <View style={s.badge} accessibilityLabel={t('unreadCount', { n: badge })}>
              <Txt variant="label" color={light.surface}>
                {String(badge)}
              </Txt>
            </View>
          ) : null}
        </Pressable>
      </Link>
    </View>
  );
}

// Hover and selection tints fade instead of snapping (spec §9, P6).
const NAV_FADE = transition(['background-color'], duration.micro);

const s = StyleSheet.create({
  root: { flex: 1, flexDirection: 'row', backgroundColor: light.canvas },
  main: { flex: 1 },
  rail: { width: RAIL, height: '100%' },
  brandRow: { flexDirection: 'row', alignItems: 'center', gap: space.md, padding: space.lg, minHeight: 72 },
  brandText: { flex: 1, minWidth: 0 },
  railBody: { paddingHorizontal: space.sm, paddingBottom: space.lg },
  group: { marginTop: space.md },
  groupHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: space.sm,
    minHeight: GROUP_HEAD,
  },
  groupHit: { minHeight: MIN_TOUCH, marginVertical: (GROUP_HEAD - MIN_TOUCH) / 2 },
  navRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.md,
    marginVertical: 1,
    borderRadius: radii.chip,
    backgroundColor: 'rgba(240,244,246,0)',
  },
  navOn: { backgroundColor: light.primaryTint },
  navHover: { backgroundColor: light.surfaceHigh },
  navLabel: { flex: 1 },
  badge: {
    alignSelf: 'center',
    minWidth: 22,
    height: 22,
    borderRadius: 11,
    paddingHorizontal: 6,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: light.badge,
  },
  footerRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingHorizontal: space.xl,
    paddingVertical: space.sm,
    minHeight: MIN_TOUCH,
  },
  topBar: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: space.sm },
  topTitle: { flex: 1, marginLeft: space.xs },
});

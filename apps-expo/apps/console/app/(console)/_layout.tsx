import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Redirect, Slot, router, useGlobalSearchParams } from 'expo-router';
import { useCallback, useEffect, useRef, useState, type ComponentRef } from 'react';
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
import { Icon, MIN_TOUCH, Txt, light, radii, space } from '@uzipsa/ui';
import {
  duration,
  easing,
  flowFade,
  GlassButton,
  GlassHeader,
  GlassSheet,
  GlassTabBar,
  pageBackdrop,
  phaseOpacity,
  transition,
  useGlass,
  usePresence,
} from '@uzipsa/ui/src/glass';

import { setConsoleLang } from '../../src/brand';
import { NAV_ON_TEXT, openLegacyConsole, useAdmin, WIDE } from '../../src/kit';
import { findSection, groupsFor, type ConsoleSection } from '../../src/nav';
import { CommandPalette, opensCommand } from '../../src/screens/command';

const RAIL = 248;
// The top bar's own height: the menu button plus its hairline.
const TOP_BAR = MIN_TOUCH + 1;
// Headings take 32 of the rail; the 더보기 button is 44 tall with negative margins, so it keeps that spacing. Not
// hitSlop: the web console ignores it.
const GROUP_HEAD = 32;
// Design v1.9 (k00): main rows 44 with 24 icons, 더보기 rows 38 with 20 icons, footer rows 40.
const MORE_ROW = 38;
const FOOT_ROW = 40;
const SEARCH_ROW = 40;
/** Reaches the 44 pt touch target from a drawn height, as the filter chips do. */
const slopTo = (h: number) => ({ top: (MIN_TOUCH - h) / 2, bottom: (MIN_TOUCH - h) / 2 });

function useCommandKey(open: () => void) {
  useEffect(() => {
    if (Platform.OS !== 'web' || typeof document === 'undefined') return undefined;
    const onKey = (e: KeyboardEvent) => {
      if (!opensCommand(e)) return;
      e.preventDefault();
      open();
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [open]);
}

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
  const { tier } = useGlass();
  const [drawer, setDrawer] = useState(false);
  const [command, setCommand] = useState(false);
  const openCommand = useCallback(() => {
    setDrawer(false);
    setCommand(true);
  }, []);
  useCommandKey(openCommand);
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
    <View style={[s.root, pageBackdrop(tier)]}>
      {rail.mounted ? (
        <View style={rail.style} {...rail.hidden}>
          <Sidebar onCommand={openCommand} />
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
        <Sidebar onNavigate={() => setDrawer(false)} onCommand={openCommand} />
      </GlassSheet>
      <CommandPalette visible={command} onClose={() => setCommand(false)} />
    </View>
  );
}

function Sidebar({ onNavigate, onCommand }: { onNavigate?: () => void; onCommand: () => void }) {
  const { t, brand, lang } = useT();
  const api = useApi();
  const { role } = useSession();
  const { section } = useGlobalSearchParams<{ section?: string }>();
  // Rows behind a switch stay out until the switches load and say it is on.
  const switches = useAdmin(['features'], adminFeatures).data;
  // 상담함's red badge: refetched with every realtime event like the other admin queries.
  const dashboard = useAdmin(['dashboard'], getDashboard);
  const groups = groupsFor(
    role,
    switches?.features,
    switches?.viewer_is_developer === true,
    dashboard.data?.console_home,
  );
  const unread = dashboard.data?.unread_threads ?? 0;
  const inMore = groups.some((g) => g.collapsible && g.sections.some((sct) => sct.slug === section));
  // Folded or open as the user left it; until they choose, it follows the route (a 더보기 route shows its row).
  const [moreChoice, setMoreChoice] = useState<boolean | null>(null);
  const moreOpen = moreChoice ?? inMore;
  const glass = useGlass();

  return (
    <GlassTabBar edge="right" style={s.rail}>
      <View style={s.brandRow}>
        {/* The brand is a name: a browser translator must not turn 우집사 into "Butler". */}
        <Txt weight="700" numberOfLines={1} {...{ translate: 'no' }}>
          {t('consoleName', { brand })}
        </Txt>
      </View>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={t('cmdSearch')}
        onPress={onCommand}
        hitSlop={slopTo(SEARCH_ROW)}
        style={({ hovered }) => [s.search, hovered ? s.navHover : null]}
      >
        <MaterialIcons name="search" size={18} color={light.inkMuted} />
        <Txt variant="small" color={light.inkMuted} style={s.navLabel}>
          {t('cmdSearch')}
        </Txt>
        {/* The keyboard shortcut means nothing on a phone (the drawer). */}
        {onNavigate ? null : (
          <Txt variant="small" color={light.inkMuted} style={s.kbd}>
            {t('cmdShortcut')}
          </Txt>
        )}
      </Pressable>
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
                  style={[s.groupHead, s.groupHit, s.moreHead]}
                >
                  <Txt variant="label" color={light.inkSoft}>
                    {t(g.label)}
                  </Txt>
                  <MaterialIcons name={open ? 'expand-less' : 'expand-more'} size={20} color={light.inkSoft} />
                </Pressable>
              ) : (
                <Txt variant="label" color={light.inkMuted} style={[s.groupHead, s.groupLabel]}>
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
                      small={g.collapsible === true}
                    />
                  ))
                : null}
            </View>
          );
        })}
      </ScrollView>
      <View style={s.foot}>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={t('moreLanguage')}
          onPress={() => setConsoleLang(lang === 'ko' ? 'en' : 'ko')}
          hitSlop={slopTo(FOOT_ROW)}
          style={s.footerRow}
        >
          <MaterialIcons name="translate" size={20} color={light.inkSoft} />
          {/* Each language named in itself, so either reader finds the way back. */}
          <Txt color={light.inkSoft} style={s.footText}>
            {lang === 'ko' ? 'English' : '한국어'}
          </Txt>
        </Pressable>
        {switches?.features?.legacy_admin_off === true ? null : (
          <Pressable
            accessibilityRole="link"
            onPress={openLegacyConsole}
            hitSlop={slopTo(FOOT_ROW)}
            style={s.footerRow}
          >
            <MaterialIcons name="open-in-new" size={20} color={light.inkSoft} />
            <Txt color={light.inkSoft} style={s.footText}>
              {t('legacyConsole')}
            </Txt>
          </Pressable>
        )}
        {/* The whole row is the switch: a full-size target and one tab stop; the Switch only shows the state. */}
        <Pressable
          accessibilityRole="switch"
          accessibilityState={{ checked: glass.solid }}
          accessibilityLabel={t('cGlassOff')}
          onPress={() => glass.setSolid(!glass.solid)}
          hitSlop={slopTo(FOOT_ROW)}
          style={s.footerRow}
        >
          <MaterialIcons name="blur-off" size={20} color={light.inkSoft} />
          <Txt color={light.inkSoft} numberOfLines={1} style={[s.navLabel, s.footText]}>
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
        <Pressable
          accessibilityRole="link"
          onPress={() => goTo('/licenses', onNavigate)}
          hitSlop={slopTo(FOOT_ROW)}
          style={s.footerRow}
        >
          <MaterialIcons name="description" size={20} color={light.inkSoft} />
          <Txt color={light.inkSoft} style={s.footText}>
            {t('moreLicenses')}
          </Txt>
        </Pressable>
        <Pressable
          accessibilityRole="button"
          onPress={() => void logout(api)}
          hitSlop={slopTo(FOOT_ROW)}
          style={s.footerRow}
        >
          <MaterialIcons name="logout" size={20} color={light.inkSoft} />
          <Txt color={light.inkSoft} style={s.footText}>
            {t('logout')}
          </Txt>
        </Pressable>
      </View>
    </GlassTabBar>
  );
}

function NavRow({
  section,
  selected,
  onNavigate,
  badge,
  small = false,
}: {
  section: ConsoleSection;
  selected: boolean;
  onNavigate?: () => void;
  badge: number;
  /** A 더보기 row: 38 tall, 20 icon, 14 soft text. */
  small?: boolean;
}) {
  const { t } = useT();
  const [hovered, setHovered] = useState(false);
  const box = useRef<ComponentRef<typeof View>>(null);
  // The rail scrolls: a selected row below the fold (설정, 활동 기록 …) is brought into view.
  useEffect(() => {
    if (selected && Platform.OS === 'web') {
      // Centred: never flush against the footer line or under the search box.
      (box.current as unknown as HTMLElement | null)?.scrollIntoView?.({ block: 'center' });
    }
  }, [selected]);
  const style = StyleSheet.flatten([
    s.navRow,
    small ? s.navRowSmall : null,
    selected ? s.navOn : hovered ? s.navHover : null,
    NAV_FADE,
  ]);
  return (
    <View ref={box}>
      <Pressable
        accessibilityRole="link"
        accessibilityState={{ selected }}
        onPress={() => goTo(`/${section.slug}`, onNavigate)}
        {...{ 'aria-current': selected ? 'page' : undefined }}
        onHoverIn={() => setHovered(true)}
        onHoverOut={() => setHovered(false)}
        hitSlop={small ? slopTo(MORE_ROW) : undefined}
        style={style}
      >
        <Icon id={section.icon} size={small ? 20 : 24} />
        <Txt
          weight={selected ? '700' : '400'}
          color={selected ? NAV_ON_TEXT : small ? light.inkSoft : light.ink}
          style={[s.navLabel, small ? s.smallText : null]}
        >
          {t(section.label)}
        </Txt>
        {badge > 0 ? (
          <View style={s.badge} accessibilityLabel={t('unreadCount', { n: badge })}>
            <Txt variant="label" weight="700" color={light.surface} style={s.badgeText}>
              {String(badge)}
            </Txt>
          </View>
        ) : null}
      </Pressable>
    </View>
  );
}

/**
 * A menu tap: the router changes the page in place, the new section dissolving in (a Link around a Pressable lost its
 * click to the Pressable on the web, so the browser followed the href and reloaded the whole console).
 */
function goTo(path: string, onNavigate?: () => void) {
  onNavigate?.();
  flowFade(() => router.navigate(path as never));
}

// Hover and selection tints fade instead of snapping (spec §9, P6).
const NAV_FADE = transition(['background-color'], duration.micro);

const s = StyleSheet.create({
  root: { flex: 1, flexDirection: 'row', backgroundColor: light.canvas },
  main: { flex: 1 },
  rail: { width: RAIL, height: '100%' },
  brandRow: { flexDirection: 'row', alignItems: 'center', minHeight: 64, paddingHorizontal: space.lg },
  search: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    minHeight: SEARCH_ROW,
    marginHorizontal: space.md,
    marginBottom: space.sm,
    paddingHorizontal: space.md,
    borderWidth: 1,
    borderColor: light.line,
    borderRadius: radii.chip,
  },
  kbd: { fontSize: 11 },
  railBody: { paddingHorizontal: space.md, paddingTop: space.xs, paddingBottom: space.lg, gap: 2 },
  group: { gap: 2 },
  groupHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: space.xs,
    minHeight: GROUP_HEAD,
  },
  groupLabel: { fontSize: 12 },
  groupHit: { minHeight: MIN_TOUCH, marginVertical: (GROUP_HEAD - MIN_TOUCH) / 2 },
  moreHead: { marginTop: space.sm },
  navRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    minHeight: MIN_TOUCH,
    paddingHorizontal: space.md,
    borderRadius: radii.chip,
    backgroundColor: 'rgba(240,244,246,0)',
  },
  navRowSmall: { minHeight: MORE_ROW },
  navOn: { backgroundColor: light.primaryTint },
  navHover: { backgroundColor: light.surfaceHigh },
  navLabel: { flex: 1 },
  smallText: { fontSize: 14 },
  badge: {
    alignSelf: 'center',
    minWidth: 20,
    height: 20,
    borderRadius: 10,
    paddingHorizontal: 6,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: light.badge,
  },
  badgeText: { fontSize: 12, lineHeight: 16 },
  foot: { borderTopWidth: 1, borderTopColor: light.line, padding: space.sm },
  footerRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingHorizontal: space.md,
    minHeight: FOOT_ROW,
  },
  footText: { fontSize: 14 },
  topBar: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: space.sm },
  topTitle: { flex: 1, marginLeft: space.xs },
});

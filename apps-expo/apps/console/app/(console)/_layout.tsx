import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Link, Redirect, Slot, useGlobalSearchParams } from 'expo-router';
import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, View, useWindowDimensions } from 'react-native';

import { getDashboard, logout, useApi, useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { Hairline, Icon, MIN_TOUCH, Txt, light, radii, space } from '@uzipsa/ui';

import { openLegacyConsole, useAdmin, WIDE } from '../../src/kit';
import { groupsFor, type ConsoleSection } from '../../src/nav';

const RAIL = 248;

/** Signed-in shell: sidebar (wide) or drawer (narrow) around the current section. */
export default function ConsoleLayout() {
  const { signedIn } = useSession();
  const { width } = useWindowDimensions();
  const [drawer, setDrawer] = useState(false);
  const { t } = useT();
  if (!signedIn) return <Redirect href="/login" />;
  const wide = width >= WIDE;
  return (
    <View style={s.root}>
      {wide ? <Sidebar /> : null}
      <View style={s.main}>
        {!wide ? (
          <View style={s.topBar}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={t('navGroupMain')}
              onPress={() => setDrawer(true)}
              style={s.iconButton}
            >
              <MaterialIcons name="menu" size={24} color={light.ink} />
            </Pressable>
          </View>
        ) : null}
        <Slot />
      </View>
      {!wide && drawer ? (
        <View style={StyleSheet.absoluteFill}>
          <Pressable
            style={s.scrim}
            accessibilityRole="button"
            accessibilityLabel={t('navCloseMenu')}
            onPress={() => setDrawer(false)}
          />
          <View style={s.drawer}>
            <Sidebar onNavigate={() => setDrawer(false)} />
          </View>
        </View>
      ) : null}
    </View>
  );
}

function Sidebar({ onNavigate }: { onNavigate?: () => void }) {
  const { t, brand } = useT();
  const api = useApi();
  const { role } = useSession();
  const { section } = useGlobalSearchParams<{ section?: string }>();
  const groups = groupsFor(role);
  // 상담함's red badge: refetched with every realtime event like the other admin queries.
  const dashboard = useAdmin(['dashboard'], getDashboard);
  const unread = dashboard.data?.unread_threads ?? 0;
  const inMore = groups.some((g) => g.collapsible && g.sections.some((sct) => sct.slug === section));
  const [moreOpen, setMoreOpen] = useState(inMore);

  return (
    <View style={s.rail}>
      <View style={s.brandRow}>
        <Icon id="brand_confirm_check" size={28} />
        <Txt variant="titleSmall" weight="700">
          {t('consoleName', { brand })}
        </Txt>
      </View>
      <ScrollView contentContainerStyle={s.railBody}>
        {groups.map((g) => {
          const open = !g.collapsible || moreOpen;
          return (
            <View key={g.label} style={s.group}>
              {g.collapsible ? (
                <Pressable
                  accessibilityRole="button"
                  accessibilityState={{ expanded: open }}
                  onPress={() => setMoreOpen(!moreOpen)}
                  style={s.groupHead}
                >
                  <Txt variant="label" color={light.inkMuted}>
                    {t(g.label)}
                  </Txt>
                  <MaterialIcons name={open ? 'expand-less' : 'expand-more'} size={20} color={light.inkMuted} />
                </Pressable>
              ) : (
                <Txt variant="label" color={light.inkMuted} style={s.groupHead}>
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
      <Pressable accessibilityRole="link" onPress={openLegacyConsole} style={s.footerRow}>
        <MaterialIcons name="open-in-new" size={20} color={light.inkSoft} />
        <Txt color={light.inkSoft}>{t('legacyConsole')}</Txt>
      </Pressable>
      <Pressable accessibilityRole="button" onPress={() => void logout(api)} style={s.footerRow}>
        <MaterialIcons name="logout" size={20} color={light.inkSoft} />
        <Txt color={light.inkSoft}>{t('logout')}</Txt>
      </Pressable>
    </View>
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
  return (
    <Link href={`/${section.slug}`} asChild onPress={onNavigate}>
      <Pressable
        accessibilityRole="link"
        accessibilityState={{ selected }}
        style={({ hovered }) => [s.navRow, selected ? s.navOn : hovered ? s.navHover : null]}
      >
        <Icon id={section.icon} size={24} />
        <Txt weight={selected ? '700' : '400'} style={s.navLabel}>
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
  );
}

const s = StyleSheet.create({
  root: { flex: 1, flexDirection: 'row', backgroundColor: light.canvas },
  main: { flex: 1 },
  rail: {
    width: RAIL,
    height: '100%',
    backgroundColor: light.surface,
    borderRightWidth: 1,
    borderRightColor: light.line,
  },
  brandRow: { flexDirection: 'row', alignItems: 'center', gap: space.sm, padding: space.lg },
  railBody: { paddingHorizontal: space.sm, paddingBottom: space.lg },
  group: { marginTop: space.md },
  groupHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: space.sm,
    minHeight: 32,
  },
  navRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    minHeight: MIN_TOUCH + 4,
    paddingHorizontal: space.md,
    borderRadius: radii.input,
  },
  navOn: { backgroundColor: light.primaryTint },
  navHover: { backgroundColor: light.surfaceHigh },
  navLabel: { flex: 1 },
  badge: {
    minWidth: 22,
    height: 22,
    borderRadius: 11,
    paddingHorizontal: 6,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: light.badge,
  },
  footerRow: { flexDirection: 'row', alignItems: 'center', gap: space.md, padding: space.lg, minHeight: MIN_TOUCH },
  topBar: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: space.sm,
    backgroundColor: light.surface,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  iconButton: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  scrim: { position: 'absolute', top: 0, right: 0, bottom: 0, left: 0, backgroundColor: 'rgba(23,35,44,0.4)' },
  drawer: { position: 'absolute', top: 0, bottom: 0, left: 0 },
});

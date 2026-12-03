import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery } from '@tanstack/react-query';
import { Redirect, Tabs } from 'expo-router';
import type { ComponentProps } from 'react';
import { StyleSheet } from 'react-native';

import { myCapabilities, teamChat, useApi, useSession } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { light } from '@uzipsa/ui';
import { GlassTabBar } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { FIELD_STEP } from '../../src/kit';
import { RequireUnlock } from '../../src/lock';
import { moreRows, TAB_ROUTES, teamTabs } from '../../src/tabs';

/** Until team-app push lands with the first store build, the chat badge is how a crew sees an office reply. */
const BADGE_POLL_MS = 60_000;

type Glyph = ComponentProps<typeof MaterialIcons>['name'];

function icon(name: Glyph) {
  return function TabIcon({ focused }: { focused: boolean }) {
    return <MaterialIcons name={name} size={28} color={focused ? light.ink : light.inkMuted} />;
  };
}

const TabBack = () => <GlassTabBar style={StyleSheet.absoluteFill} />;

/** Hidden routes keep a title and glyph too: the title names the screen in history, the glyph is never drawn. */
type TabRoute = (typeof TAB_ROUTES)[number];

const TAB: Record<TabRoute, { label: MessageKey; glyph: Glyph }> = {
  jobs: { label: 'tmTabJobs', glyph: 'event-note' },
  crew: { label: 'crTab', glyph: 'groups' },
  chat: { label: 'tmTabChat', glyph: 'chat-bubble-outline' },
  more: { label: 'tabMore', glyph: 'more-horiz' },
  me: { label: 'tmTabMe', glyph: 'person-outline' },
  settle: { label: 'tmTabSettle', glyph: 'payments' },
  stats: { label: 'tmTabStats', glyph: 'insights' },
  notices: { label: 'tmTabNotices', glyph: 'campaign' },
  vault: { label: 'vltTeamTitle', glyph: 'vpn-key' },
};

/**
 * At most five tabs (src/tabs.ts): 작업 (team leaders only, from /v1/me/capabilities) · 근무 (worker pool, M3.3) · 채팅 ·
 * 더보기 (정산, 통계, 공지, 공용 계정) · 내 정보. The server still checks every call.
 */
export default function TabsLayout() {
  const api = useApi();
  const { t } = useT();
  const { signedIn } = useSession();
  const me = useQuery({ queryKey: teamKeys.me, queryFn: () => myCapabilities(api), enabled: signedIn });
  const chat = useQuery({
    queryKey: teamKeys.chat,
    queryFn: () => teamChat(api),
    enabled: signedIn && me.isSuccess,
    refetchInterval: BADGE_POLL_MS,
  });
  if (!signedIn) return <Redirect href="/sign-in" />;
  const bar: string[] = teamTabs(me.data?.actor);
  const reachable: string[] = [...bar, ...moreRows(me.data?.actor, true)];
  // In the bar: a button named by its title alone (the default counts the hidden routes too). Under 더보기: a route
  // without a button. Neither (a worker's 작업 or 정산): href null, which sends the route back to the first tab.
  const placement = (name: TabRoute) =>
    bar.includes(name)
      ? { tabBarAccessibilityLabel: t(TAB[name].label) }
      : reachable.includes(name)
        ? { tabBarButton: () => null }
        : { href: null };
  return (
    <RequireUnlock>
      <Tabs
        backBehavior="history"
        screenOptions={{
          headerShown: false,
          animation: 'fade',
          tabBarActiveTintColor: light.ink,
          tabBarInactiveTintColor: light.inkMuted,
          tabBarLabelStyle: { fontSize: 12 + FIELD_STEP, fontWeight: '600' },
          tabBarStyle: { position: 'absolute', borderTopWidth: 0, backgroundColor: 'transparent', elevation: 0 },
          tabBarBackground: TabBack,
        }}
      >
        {TAB_ROUTES.map((name) => (
          <Tabs.Screen
            key={name}
            name={name}
            options={{
              title: t(TAB[name].label),
              tabBarIcon: icon(TAB[name].glyph),
              tabBarBadge: name === 'chat' ? chat.data?.unread_member || undefined : undefined,
              ...placement(name),
            }}
          />
        ))}
      </Tabs>
    </RequireUnlock>
  );
}

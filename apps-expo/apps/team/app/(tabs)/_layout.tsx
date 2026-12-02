import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery } from '@tanstack/react-query';
import { Redirect, Tabs } from 'expo-router';
import type { ComponentProps } from 'react';
import { StyleSheet } from 'react-native';

import { myCapabilities, teamChat, useApi, useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { light } from '@uzipsa/ui';
import { GlassTabBar } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { FIELD_STEP } from '../../src/kit';
import { RequireUnlock } from '../../src/lock';

/** Until team-app push lands with the first store build, the chat badge is how a crew sees an office reply. */
const BADGE_POLL_MS = 60_000;

type Glyph = ComponentProps<typeof MaterialIcons>['name'];

function icon(name: Glyph) {
  return function TabIcon({ focused }: { focused: boolean }) {
    return <MaterialIcons name={name} size={28} color={focused ? light.ink : light.inkMuted} />;
  };
}

const TabBack = () => <GlassTabBar style={StyleSheet.absoluteFill} />;

/** 작업 and 정산 (team leaders only, from /v1/me/capabilities) · 근무 (worker pool, M3.3) · 통계 · 채팅 · 공지 · 내 정보. The server still checks every call. */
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
  const leader = me.data?.actor === 'team_leader';
  return (
    <RequireUnlock>
      <Tabs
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
        <Tabs.Screen
          name="jobs"
          options={{ title: t('tmTabJobs'), tabBarIcon: icon('event-note'), href: leader ? undefined : null }}
        />
        <Tabs.Screen
          name="settle"
          options={{ title: t('tmTabSettle'), tabBarIcon: icon('payments'), href: leader ? undefined : null }}
        />
        <Tabs.Screen name="crew" options={{ title: t('crTab'), tabBarIcon: icon('groups') }} />
        <Tabs.Screen name="stats" options={{ title: t('tmTabStats'), tabBarIcon: icon('insights') }} />
        <Tabs.Screen
          name="chat"
          options={{
            title: t('tmTabChat'),
            tabBarIcon: icon('chat-bubble-outline'),
            tabBarBadge: chat.data?.unread_member || undefined,
          }}
        />
        <Tabs.Screen name="notices" options={{ title: t('tmTabNotices'), tabBarIcon: icon('campaign') }} />
        <Tabs.Screen name="me" options={{ title: t('tmTabMe'), tabBarIcon: icon('person-outline') }} />
      </Tabs>
    </RequireUnlock>
  );
}

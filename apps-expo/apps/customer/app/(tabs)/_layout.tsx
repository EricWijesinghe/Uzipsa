import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Tabs } from 'expo-router';
import type { ComponentProps } from 'react';

import { useT } from '@uzipsa/i18n';
import { light } from '@uzipsa/ui';

type Glyph = ComponentProps<typeof MaterialIcons>['name'];

function icon(name: Glyph) {
  return function TabIcon({ focused }: { focused: boolean }) {
    return <MaterialIcons name={name} size={26} color={focused ? light.ink : light.inkMuted} />;
  };
}

/** 홈 · 내 예약 · 상담 · 더보기. Tabs stay mounted, so each keeps its scroll position. */
export default function TabsLayout() {
  const { t } = useT();
  return (
    <Tabs
      screenOptions={{
        headerShown: false,
        tabBarActiveTintColor: light.ink,
        tabBarInactiveTintColor: light.inkMuted,
        tabBarLabelStyle: { fontSize: 12, fontWeight: '600' },
        tabBarStyle: { borderTopColor: light.line, backgroundColor: light.surface },
      }}
    >
      <Tabs.Screen name="index" options={{ title: t('tabHome'), tabBarIcon: icon('home') }} />
      <Tabs.Screen name="bookings" options={{ title: t('tabBookings'), tabBarIcon: icon('person-outline') }} />
      <Tabs.Screen name="chat" options={{ title: t('tabChat'), tabBarIcon: icon('chat-bubble-outline') }} />
      <Tabs.Screen name="more" options={{ title: t('tabMore'), tabBarIcon: icon('more-horiz') }} />
    </Tabs>
  );
}

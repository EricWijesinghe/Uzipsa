import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Tabs, useRouter } from 'expo-router';
import { useEffect, type ComponentProps } from 'react';

import { useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { light } from '@uzipsa/ui';

import { useThreads } from '../../src/api';
import { loadPending } from '../../src/pending';

type Glyph = ComponentProps<typeof MaterialIcons>['name'];

function icon(name: Glyph) {
  return function TabIcon({ focused }: { focused: boolean }) {
    return <MaterialIcons name={name} size={26} color={focused ? light.ink : light.inkMuted} />;
  };
}

/**
 * 홈 · 내 예약 · 상담 · 더보기. Tabs stay mounted, so each keeps its scroll position. The 상담 tab shows the unread
 * count; a payment left pending on this device for this member is asked about again on start.
 */
export default function TabsLayout() {
  const { t } = useT();
  const router = useRouter();
  const { signedIn, subject } = useSession();
  const unread = (useThreads().data ?? []).reduce((n, th) => n + (th.unread_member ?? 0), 0);

  useEffect(() => {
    if (!signedIn) return;
    void loadPending(subject).then((p) => {
      if (p)
        router.push({
          pathname: '/pay/confirm',
          params: { checkout: p.checkout, payment: p.payment, booking: p.booking },
        });
    });
  }, [signedIn, subject, router]);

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
      <Tabs.Screen
        name="chat"
        options={{
          title: t('tabChat'),
          tabBarIcon: icon('chat-bubble-outline'),
          tabBarBadge: unread > 0 ? unread : undefined,
        }}
      />
      <Tabs.Screen name="more" options={{ title: t('tabMore'), tabBarIcon: icon('more-horiz') }} />
    </Tabs>
  );
}

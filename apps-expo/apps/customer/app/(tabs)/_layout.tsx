import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Tabs } from 'expo-router';
import { useRouter } from '../../src/router';
import { useEffect, type ComponentProps } from 'react';
import { Platform } from 'react-native';

import { useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { light } from '@uzipsa/ui';
import { FlowTabBar } from '@uzipsa/ui/src/glass';

import { useThreads } from '../../src/api';
import { loadPending } from '../../src/pending';

type Glyph = ComponentProps<typeof MaterialIcons>['name'];

/** The outline glyph off and the filled one on: the tab bar crossfades between them. */
function icon(off: Glyph, on: Glyph = off) {
  return function TabIcon({ focused, size }: { focused: boolean; size: number }) {
    return <MaterialIcons name={focused ? on : off} size={size} color={focused ? light.ink : light.inkMuted} />;
  };
}

/**
 * 홈 · 내 예약 · 상담 · 더보기 on the flowing tab bar (its pill glides, pages cross-dissolve). Tabs
 * stay mounted, so each keeps its scroll position. The 상담 tab shows the unread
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
      tabBar={(p) => <FlowTabBar {...p} />}
      // The web dissolves pages in the tab bar (a view transition); native fades over the page colour, never white.
      screenOptions={{
        headerShown: false,
        animation: Platform.OS === 'web' ? 'none' : 'fade',
        sceneStyle: { backgroundColor: light.surface },
      }}
    >
      <Tabs.Screen name="index" options={{ title: t('tabHome'), tabBarIcon: icon('home') }} />
      <Tabs.Screen
        name="bookings"
        options={{ title: t('tabBookings'), tabBarIcon: icon('person-outline', 'person') }}
      />
      <Tabs.Screen
        name="chat"
        options={{
          title: t('tabChat'),
          tabBarIcon: icon('chat-bubble-outline', 'chat-bubble'),
          tabBarBadge: unread > 0 ? unread : undefined,
        }}
      />
      <Tabs.Screen name="more" options={{ title: t('tabMore'), tabBarIcon: icon('more-horiz') }} />
    </Tabs>
  );
}

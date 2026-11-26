import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { AppState } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';

import { ApiProvider, bindRealtime, Realtime } from '@uzipsa/api';
import { initI18n } from '@uzipsa/i18n';
import { light, ToastProvider } from '@uzipsa/ui';

import { createAppApi, createQueryClient } from '../src/api';

initI18n('ko');
const api = createAppApi();
const queryClient = createQueryClient();
const realtime = new Realtime(api);
bindRealtime(queryClient, realtime, 'customer');

export default function RootLayout() {
  const [ready, setReady] = useState(false);

  useEffect(() => {
    // Unreadable storage leaves the app signed out, which is where the user would start anyway.
    api.session
      .restore()
      .catch(() => api.session.clear())
      .finally(() => setReady(true));
    // A different account must never see the last one's data; live updates follow the signed-in member.
    let subject = api.session.snapshot().subject;
    const follow = () => {
      const next = api.session.snapshot();
      const changed = next.subject !== subject;
      if (changed) queryClient.clear();
      subject = next.subject;
      if (!next.signedIn) realtime.disconnect();
      else if (changed) realtime.reconnect();
      else realtime.connect();
    };
    follow();
    const unsubscribe = api.session.subscribe(follow);
    const foreground = AppState.addEventListener('change', (s) => {
      if (s === 'active' && api.session.snapshot().signedIn) realtime.reconnect();
    });
    return () => {
      unsubscribe();
      foreground.remove();
    };
  }, []);

  if (!ready) return null;
  return (
    <SafeAreaProvider>
      <ApiProvider api={api}>
        <QueryClientProvider client={queryClient}>
          <ToastProvider>
            <StatusBar style="dark" />
            <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: light.surface } }}>
              <Stack.Screen name="sign-in" options={{ presentation: 'modal' }} />
              <Stack.Screen
                name="pay/[checkoutId]"
                options={{ presentation: 'fullScreenModal', gestureEnabled: false }}
              />
            </Stack>
          </ToastProvider>
        </QueryClientProvider>
      </ApiProvider>
    </SafeAreaProvider>
  );
}

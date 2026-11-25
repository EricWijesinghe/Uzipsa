import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { SafeAreaProvider } from 'react-native-safe-area-context';

import { ApiProvider } from '@uzipsa/api';
import { initI18n } from '@uzipsa/i18n';
import { light } from '@uzipsa/ui';

import { createAppApi, createQueryClient } from '../src/api';

initI18n('ko');
const api = createAppApi();
const queryClient = createQueryClient();

export default function RootLayout() {
  const [ready, setReady] = useState(false);

  useEffect(() => {
    // Unreadable storage leaves the app signed out, which is where the user would start anyway.
    api.session
      .restore()
      .catch(() => api.session.clear())
      .finally(() => setReady(true));
    // A different account must never see the last one's data.
    let subject = api.session.snapshot().subject;
    return api.session.subscribe(() => {
      const next = api.session.snapshot().subject;
      if (next !== subject) queryClient.clear();
      subject = next;
    });
  }, []);

  if (!ready) return null;
  return (
    <SafeAreaProvider>
      <ApiProvider api={api}>
        <QueryClientProvider client={queryClient}>
          <StatusBar style="dark" />
          <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: light.surface } }}>
            <Stack.Screen name="sign-in" options={{ presentation: 'modal' }} />
          </Stack>
        </QueryClientProvider>
      </ApiProvider>
    </SafeAreaProvider>
  );
}

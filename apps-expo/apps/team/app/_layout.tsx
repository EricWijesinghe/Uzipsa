import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';

import { ApiProvider } from '@uzipsa/api';
import { initI18n, pickLang } from '@uzipsa/i18n';
import { light, ToastProvider } from '@uzipsa/ui';

import { createQueryClient, createTeamApi } from '../src/api';
import { OfflineProvider } from '../src/offline';
import { GlassPrefProvider } from '../src/store';

initI18n(pickLang(null, Intl.DateTimeFormat().resolvedOptions().locale));
const api = createTeamApi();
const queryClient = createQueryClient();

/** Restores the session, then the stack: sign-in, the tabs and job detail, over the leader's offline store. White theme only. */
export default function RootLayout() {
  const [ready, setReady] = useState(false);
  useEffect(() => {
    // Unreadable storage starts signed out; the stored session itself is never wiped for it.
    api.session
      .restore()
      .catch(() => undefined)
      .finally(() => setReady(true));
    let subject = api.session.snapshot().subject;
    return api.session.subscribe(() => {
      const next = api.session.snapshot().subject;
      if (next !== subject) queryClient.clear();
      subject = next;
    });
  }, []);
  if (!ready) return null;
  return (
    <ApiProvider api={api}>
      <QueryClientProvider client={queryClient}>
        <GlassPrefProvider>
          <ToastProvider>
            <OfflineProvider>
              <StatusBar style="dark" />
              <Stack
                screenOptions={{
                  headerShown: false,
                  contentStyle: { backgroundColor: light.canvas },
                  animation: 'fade',
                }}
              />
            </OfflineProvider>
          </ToastProvider>
        </GlassPrefProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
}

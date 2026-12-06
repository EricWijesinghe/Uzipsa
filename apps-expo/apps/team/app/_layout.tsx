import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { View } from 'react-native';

import { ApiProvider } from '@uzipsa/api';
import { initI18n, restoreLang } from '@uzipsa/i18n';
import { light, ToastProvider } from '@uzipsa/ui';
import { stackFlow } from '@uzipsa/ui/src/glass';

import { createQueryClient, createTeamApi } from '../src/api';
import { createTeamLock, TeamLockGate } from '../src/lock';
import { OfflineProvider } from '../src/offline';
import { appStore, GlassPrefProvider, LANG_KEY } from '../src/store';

initI18n('ko');
const api = createTeamApi();
const queryClient = createQueryClient();
const lock = createTeamLock(api);

/** Restores the session, then the stack: sign-in, the tabs and job detail, over the leader's offline store. White theme only. */
export default function RootLayout() {
  const [ready, setReady] = useState(false);
  useEffect(() => {
    // Unreadable storage starts signed out in Korean; the stored session itself is never wiped for it.
    void Promise.allSettled([api.session.restore(), restoreLang(appStore(), LANG_KEY)]).finally(() => setReady(true));
    let subject = api.session.snapshot().subject;
    return api.session.subscribe(() => {
      const next = api.session.snapshot().subject;
      if (next !== subject) queryClient.clear();
      subject = next;
    });
  }, []);
  // While the stored session is read (a few ms): paper of the screens' colour, not an empty frame.
  // shortcut: no launch-screen hold, this binary has no expo-splash-screen; hold it once R2 adds the module.
  if (!ready) return <View style={{ flex: 1, backgroundColor: light.canvas }} />;
  return (
    <ApiProvider api={api}>
      <QueryClientProvider client={queryClient}>
        <GlassPrefProvider>
          <ToastProvider>
            <OfflineProvider>
              <StatusBar style="dark" />
              <TeamLockGate lock={lock}>
                <Stack
                  screenOptions={{
                    headerShown: false,
                    contentStyle: { backgroundColor: light.canvas },
                    ...stackFlow,
                  }}
                />
              </TeamLockGate>
            </OfflineProvider>
          </ToastProvider>
        </GlassPrefProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
}

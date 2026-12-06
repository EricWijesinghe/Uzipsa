import { QueryClientProvider } from '@tanstack/react-query';
import { loadAsync } from 'expo-font';
import { Stack, type ErrorBoundaryProps } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { AppState, Platform } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';

import { ApiProvider, bindRealtime, Realtime } from '@uzipsa/api';
import { initI18n } from '@uzipsa/i18n';
import { light, setTextFont, TEXT_FACES, TEXT_FONT_FILES, ToastProvider } from '@uzipsa/ui';
import { sheetFlow, stackFlow } from '@uzipsa/ui/src/glass';

import { createAppApi, createQueryClient } from '../src/api';
import { AppGates, BrandProvider, CONFIG_KEY, CrashScreen, installErrorReporting } from '../src/gates';
import { CustomerGlass } from '../src/glass';
import { migrateLegacySession, type MigrationResult } from '../src/legacy';
import { restoreCustomerLang } from '../src/lang';
import { NativeServices } from '../src/native';

initI18n('ko');
// The design's face (Uzipsa Sans, a Pretendard subset) before the first render; if it cannot load, the platform font stands in.
const fontsReady = loadAsync(TEXT_FONT_FILES).then(
  () => setTextFont(TEXT_FACES),
  () => undefined,
);
const api = createAppApi();
const queryClient = createQueryClient();
const realtime = new Realtime(api);
bindRealtime(queryClient, realtime, 'customer');
installErrorReporting(api);

// A desktop browser shows the app as one centred column (amounts next to their labels, tiles keep their badges).
const DESKTOP_COLUMN = 720;
const WIDE =
  Platform.OS === 'web' ? { width: '100%' as const, maxWidth: DESKTOP_COLUMN, alignSelf: 'center' as const } : null;

/** A screen that throws while rendering: the error is reported and the customer can try again (expo-router). */
export function ErrorBoundary({ error, retry }: ErrorBoundaryProps) {
  return <CrashScreen api={api} error={error} retry={() => void retry()} />;
}

export default function RootLayout() {
  const [ready, setReady] = useState(false);

  useEffect(() => {
    // The 1.6.x app's sign-in moves over before the first restore (B3). A locked keychain (a launch from a push) or a
    // module error is tried again on the next foreground; stored tokens are never wiped for it, the app only starts
    // signed out meanwhile.
    let settled = false;
    const boot = async () => {
      const migrated = await migrateLegacySession().catch((): MigrationResult => 'retry');
      await api.session.restore();
      settled = migrated !== 'retry';
    };
    // Korean unless the customer picked English in 더보기 (whatever the phone language is).
    void Promise.allSettled([boot(), restoreCustomerLang(), fontsReady]).finally(() => setReady(true));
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
      if (s === 'active') void queryClient.invalidateQueries({ queryKey: CONFIG_KEY }); // maintenance, version floor
      if (s === 'active' && api.session.snapshot().signedIn) realtime.reconnect();
      if (s === 'active' && !settled) void boot().catch(() => undefined);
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
          <BrandProvider>
            <CustomerGlass>
              <ToastProvider>
                <StatusBar style="dark" />
                <AppGates>
                  <Stack
                    screenOptions={{
                      headerShown: false,
                      contentStyle: [{ backgroundColor: light.surface }, WIDE],
                      ...stackFlow,
                    }}
                  >
                    <Stack.Screen name="sign-in" options={sheetFlow} />
                    <Stack.Screen
                      name="pay/[checkoutId]"
                      options={{ presentation: 'fullScreenModal', gestureEnabled: false }}
                    />
                  </Stack>
                </AppGates>
                <NativeServices />
              </ToastProvider>
            </CustomerGlass>
          </BrandProvider>
        </QueryClientProvider>
      </ApiProvider>
    </SafeAreaProvider>
  );
}

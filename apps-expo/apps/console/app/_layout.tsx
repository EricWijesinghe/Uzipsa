import { QueryClientProvider } from '@tanstack/react-query';
import { loadAsync } from 'expo-font';
import { Stack } from 'expo-router';
import { useEffect, useState } from 'react';

import { ApiProvider, bindRealtime, Realtime } from '@uzipsa/api';
import { initI18n } from '@uzipsa/i18n';
import { light, setTextFont, TEXT_FACES, TEXT_FONT_FILES, ToastProvider } from '@uzipsa/ui';
import { GlassProvider, stackFlow } from '@uzipsa/ui/src/glass';

import { createConsoleApi, createQueryClient } from '../src/api';
import { ConsoleBrand, restoreConsoleLang, startLang } from '../src/brand';
import { ConsoleLockGate, createConsoleLock } from '../src/lock';
import { installPasskeys } from '../src/passkeys';
import { StepUpProvider } from '../src/stepup';

initI18n(startLang());
installPasskeys();
// The design's face (Uzipsa Sans, a Pretendard subset) before the first render; if it cannot load, the platform font stands in.
const fontsReady = loadAsync(TEXT_FONT_FILES).then(
  () => setTextFont(TEXT_FACES),
  () => undefined,
);
const api = createConsoleApi();
const queryClient = createQueryClient();
const lock = createConsoleLock(api);
// Live updates: any server event refetches the admin queries (lists, details, the 상담함 badge).
const realtime = new Realtime(api);
bindRealtime(queryClient, realtime, 'console');

export default function RootLayout() {
  const [ready, setReady] = useState(false);

  useEffect(() => {
    // Unreadable storage leaves the console signed out for now, but the stored session is never wiped for it: a
    // passing storage or WebCrypto error must not sign staff out of the session kept across the bundle swap (B4).
    void Promise.allSettled([api.session.restore(), restoreConsoleLang(), fontsReady]).finally(() => setReady(true));
    let subject = api.session.snapshot().subject;
    const follow = () => (api.session.snapshot().signedIn ? realtime.connect() : realtime.disconnect());
    follow();
    const stop = api.session.subscribe(() => {
      const next = api.session.snapshot().subject;
      if (next !== subject) queryClient.clear();
      subject = next;
      follow();
    });
    return () => {
      stop();
      realtime.disconnect();
    };
  }, []);

  if (!ready) return null;
  return (
    <ApiProvider api={api}>
      <QueryClientProvider client={queryClient}>
        <ConsoleBrand>
          <GlassProvider>
            <ToastProvider>
              <StepUpProvider>
                <ConsoleLockGate lock={lock}>
                  <Stack
                    screenOptions={{
                      headerShown: false,
                      contentStyle: { backgroundColor: light.canvas },
                      ...stackFlow,
                    }}
                  />
                </ConsoleLockGate>
              </StepUpProvider>
            </ToastProvider>
          </GlassProvider>
        </ConsoleBrand>
      </QueryClientProvider>
    </ApiProvider>
  );
}

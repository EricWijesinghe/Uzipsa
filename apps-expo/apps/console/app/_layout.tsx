import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { useEffect, useState } from 'react';
import { Platform } from 'react-native';

import { ApiProvider, bindRealtime, Realtime } from '@uzipsa/api';
import { initI18n } from '@uzipsa/i18n';
import { light, setTextFont, ToastProvider } from '@uzipsa/ui';
import { GlassProvider } from '@uzipsa/ui/src/glass';

import { createConsoleApi, createQueryClient } from '../src/api';
import { ConsoleBrand, restoreConsoleLang, startLang } from '../src/brand';
import { ConsoleLockGate, createConsoleLock } from '../src/lock';
import { installPasskeys } from '../src/passkeys';
import { StepUpProvider } from '../src/stepup';

initI18n(startLang());
installPasskeys();
// The previous console's face, a Pretendard subset (@font-face "Console Sans" in public/index.html, public/fonts). A CSS
// stack means nothing to iOS and Android (one unknown family, weights lost), so the store apps keep the system font.
if (Platform.OS === 'web')
  setTextFont(
    '"Console Sans", -apple-system, BlinkMacSystemFont, "Apple SD Gothic Neo", "Segoe UI", "Malgun Gothic", Roboto, sans-serif',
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
    void Promise.allSettled([api.session.restore(), restoreConsoleLang()]).finally(() => setReady(true));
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
                  <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: light.canvas } }} />
                </ConsoleLockGate>
              </StepUpProvider>
            </ToastProvider>
          </GlassProvider>
        </ConsoleBrand>
      </QueryClientProvider>
    </ApiProvider>
  );
}

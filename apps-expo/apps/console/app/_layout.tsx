import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { useEffect, useState } from 'react';

import { ApiProvider, bindRealtime, Realtime } from '@uzipsa/api';
import { initI18n } from '@uzipsa/i18n';
import { light, ToastProvider } from '@uzipsa/ui';

import { createConsoleApi, createQueryClient } from '../src/api';
import { StepUpProvider } from '../src/stepup';

initI18n('ko');
const api = createConsoleApi();
const queryClient = createQueryClient();
// Live updates: any server event refetches the admin queries (lists, details, the 상담함 badge).
const realtime = new Realtime(api);
bindRealtime(queryClient, realtime, 'console');

export default function RootLayout() {
  const [ready, setReady] = useState(false);

  useEffect(() => {
    // Unreadable storage leaves the console signed out for now, but the stored session is never wiped for it: a
    // passing storage or WebCrypto error must not sign staff out of the session kept across the bundle swap (B4).
    api.session
      .restore()
      .catch(() => undefined)
      .finally(() => setReady(true));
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
        <ToastProvider>
          <StepUpProvider>
            <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: light.canvas } }} />
          </StepUpProvider>
        </ToastProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
}

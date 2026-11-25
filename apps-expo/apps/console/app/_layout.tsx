import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { useEffect, useState } from 'react';

import { ApiProvider } from '@uzipsa/api';
import { initI18n } from '@uzipsa/i18n';
import { light } from '@uzipsa/ui';

import { createConsoleApi, createQueryClient } from '../src/api';
import { StepUpProvider } from '../src/stepup';

initI18n('ko');
const api = createConsoleApi();
const queryClient = createQueryClient();

export default function RootLayout() {
  const [ready, setReady] = useState(false);

  useEffect(() => {
    // Unreadable storage leaves the console signed out, which is where the login page starts anyway.
    api.session
      .restore()
      .catch(() => api.session.clear())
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
        <StepUpProvider>
          <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: light.canvas } }} />
        </StepUpProvider>
      </QueryClientProvider>
    </ApiProvider>
  );
}

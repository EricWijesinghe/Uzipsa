// The app's router: every screen change flows on the web (a view transition; react-native-web has no stack
// animation). Screens import `router` and `useRouter` from here instead of expo-router. Native: expo-router's own.
import { router as base, useRouter as useBase } from 'expo-router';
import { useMemo } from 'react';

import { withFlow } from '@uzipsa/ui/src/glass';

export const router = withFlow(base);

export function useRouter(): ReturnType<typeof useBase> {
  const r = useBase();
  return useMemo(() => withFlow(r), [r]);
}

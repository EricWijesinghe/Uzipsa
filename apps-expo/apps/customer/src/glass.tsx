// The customer app's glass, behind the server switch customer_glass (default off). Design v1.9 draws the customer
// app flat; off, every screen stays exactly that (tier S). On, the shared buttons and the toast turn liquid glass.
import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';

import { getFeatures, useApi } from '@uzipsa/api';
import { LiteGlassProvider } from '@uzipsa/ui/src/glass/state';

export function CustomerGlass({ children }: { children: ReactNode }) {
  const api = useApi();
  // Same query as useFeatures (booking-extras): one fetch, shared.
  const on = useQuery({ queryKey: ['features'], queryFn: () => getFeatures(api) }).data?.customer_glass === true;
  return <LiteGlassProvider on={on}>{children}</LiteGlassProvider>;
}

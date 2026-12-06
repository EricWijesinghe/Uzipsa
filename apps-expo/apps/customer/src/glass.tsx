// The customer app's glass, behind the server switch customer_glass (default on since m36, the owner's call: liquid
// glass and flowing motion in the customer app too). Off, every screen is design v1.9's flat look (tier S). Until the
// switch arrives the app shows glass, so an install with the switch on never flickers from flat to glass.
import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';

import { getFeatures, useApi } from '@uzipsa/api';
import { LiteGlassProvider } from '@uzipsa/ui/src/glass/state';

export function CustomerGlass({ children }: { children: ReactNode }) {
  const api = useApi();
  // Same query as useFeatures (booking-extras): one fetch, shared.
  const on = useQuery({ queryKey: ['features'], queryFn: () => getFeatures(api) }).data?.customer_glass !== false;
  return <LiteGlassProvider on={on}>{children}</LiteGlassProvider>;
}

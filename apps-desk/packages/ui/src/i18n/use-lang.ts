import { useSyncExternalStore } from 'react';

import { getLang, subscribeLang } from './i18n';

import type { Lang } from './i18n';

export function useLang(): Lang {
  return useSyncExternalStore(subscribeLang, getLang);
}

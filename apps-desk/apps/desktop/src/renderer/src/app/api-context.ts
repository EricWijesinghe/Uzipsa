import { createContext, use } from 'react';

import type { Api } from '@desk/api';

export const ApiContext = createContext<Api | null>(null);

export function useApi(): Api {
  const api = use(ApiContext);
  if (api === null) {
    throw new Error('useApi 는 ApiContext 안에서만 쓸 수 있다');
  }
  return api;
}

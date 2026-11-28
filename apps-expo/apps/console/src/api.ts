import { QueryClient } from '@tanstack/react-query';

import { createApi, secureKeyStore, Session } from '@uzipsa/api';

/** The console is served by the API server itself; EXPO_PUBLIC_API_BASE points a local dev build elsewhere. */
export function apiBase(): string {
  const fromEnv = process.env.EXPO_PUBLIC_API_BASE;
  if (fromEnv) return fromEnv.replace(/\/+$/, '');
  if (typeof window !== 'undefined') return window.location.origin;
  throw new Error('EXPO_PUBLIC_API_BASE is not set');
}

export const createConsoleApi = () =>
  createApi({ baseUrl: apiBase(), session: new Session(secureKeyStore, 'console') });

export const createQueryClient = () =>
  new QueryClient({ defaultOptions: { queries: { retry: 2 }, mutations: { retry: 0 } } });

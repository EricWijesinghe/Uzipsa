import { QueryClient } from '@tanstack/react-query';

import { createApi, secureKeyStore, Session } from '@uzipsa/api';

/** The console is served by the API server itself; EXPO_PUBLIC_API_BASE points a local dev build elsewhere. */
export function apiBase(): string {
  const fromEnv = process.env.EXPO_PUBLIC_API_BASE;
  if (fromEnv) return fromEnv.replace(/\/+$/, '');
  if (typeof window !== 'undefined') return window.location.origin;
  throw new Error('EXPO_PUBLIC_API_BASE is not set');
}

/** The refresh cookie is SameSite=Strict and `__Host-` (Secure): only a console on the API's own https origin uses it. */
export function refreshCookieFor(
  base: string,
  loc: { origin: string; protocol: string; hostname: string } | null,
): boolean {
  if (!loc || base !== loc.origin) return false;
  return loc.protocol === 'https:' || loc.hostname === 'localhost';
}

export const createConsoleApi = () => {
  const baseUrl = apiBase();
  const loc = typeof window !== 'undefined' && window.location ? window.location : null;
  return createApi({
    baseUrl,
    session: new Session(secureKeyStore, 'console'),
    refreshCookie: refreshCookieFor(baseUrl, loc),
  });
};

export const createQueryClient = () =>
  new QueryClient({ defaultOptions: { queries: { retry: 2 }, mutations: { retry: 0 } } });

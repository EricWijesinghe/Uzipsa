import { QueryClient, useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { Platform } from 'react-native';

import {
  createApi,
  getBooking,
  getMe,
  isApiError,
  listAddresses,
  listBookings,
  listContent,
  listCoupons,
  listThreads,
  queryKeys,
  secureKeyStore,
  Session,
  unwrap,
  useApi,
  useSession,
  type ContentItem,
} from '@uzipsa/api';
import {
  DEFAULT_SERVICE_GROUPS,
  knownServicesOnly,
  parseServiceGroups,
  type Service,
  type ServiceGroup,
} from '@uzipsa/domain';

/** API origin: EXPO_PUBLIC_API_BASE at build time; the web build defaults to the page's own origin. */
export function apiBase(): string {
  const fromEnv = process.env.EXPO_PUBLIC_API_BASE;
  if (fromEnv) return fromEnv.replace(/\/+$/, '');
  if (Platform.OS === 'web' && typeof window !== 'undefined') return window.location.origin;
  throw new Error('EXPO_PUBLIC_API_BASE is not set');
}

export const createAppApi = () => createApi({ baseUrl: apiBase(), session: new Session(secureKeyStore, 'customer') });

/**
 * Two more tries for a dropped connection or a server error; none for an answer the server meant (a missing booking,
 * no access): retrying a 404 kept a screen on its placeholder for seconds before it could say "not found".
 */
export const retryQuery = (count: number, e: unknown) =>
  !(isApiError(e) && e.status >= 400 && e.status < 500) && count < 2;

export const createQueryClient = () =>
  new QueryClient({ defaultOptions: { queries: { retry: retryQuery, staleTime: 60_000 }, mutations: { retry: 0 } } });

export function useServices() {
  const api = useApi();
  return useQuery({
    queryKey: ['services'],
    queryFn: () => unwrap<Service[]>(api.client.GET('/v1/services')),
  });
}

/**
 * Home categories. Only when the server cannot be reached (offline, timeout) do the built-in groups stand in, narrowed
 * to the services the catalogue has; a server error or a malformed answer is an error, not hidden behind defaults.
 */
export function useServiceGroups() {
  const api = useApi();
  const services = useServices().data;
  return useQuery({
    queryKey: ['service-groups'],
    queryFn: async (): Promise<readonly ServiceGroup[]> => {
      try {
        return parseServiceGroups(await unwrap(api.client.GET('/v1/service-groups')));
      } catch (e) {
        if (isApiError(e) && e.status === 0) return DEFAULT_SERVICE_GROUPS;
        throw e;
      }
    },
    select: (groups) => (groups === DEFAULT_SERVICE_GROUPS && services ? knownServicesOnly(groups, services) : groups),
  });
}

export type { ContentItem };

const PICK_PREFIX = 'service/';

/** A banner whose link is `service/<code>` is a console-picked recommendation (추천 서비스), not a banner. */
export function pickServiceCode(item: ContentItem): string | null {
  const link = item.link ?? item.body?.link;
  return typeof link === 'string' && link.startsWith(PICK_PREFIX) ? link.slice(PICK_PREFIX.length) : null;
}

/** Content stored per language; a missing language falls back to English, then Korean. */
export function pick(v: unknown, lang: string): string {
  if (typeof v === 'string') return v;
  if (typeof v === 'object' && v !== null) {
    const m = v as Record<string, unknown>;
    const s = m[lang] ?? m.en ?? m.ko;
    return typeof s === 'string' ? s : '';
  }
  return '';
}

export function useContent(kind: 'banner' | 'notice' | 'news' | 'tip' | 'faq' | 'legal') {
  const api = useApi();
  return useQuery({
    queryKey: ['content', kind],
    queryFn: () => listContent(api, kind),
  });
}

// ---- signed-in data (keys from @uzipsa/api queryKeys, so realtime events reach them) ----

export function useMe() {
  const api = useApi();
  const { signedIn } = useSession();
  return useQuery({ queryKey: queryKeys.me, enabled: signedIn, queryFn: () => getMe(api) });
}

export function useAddresses() {
  const api = useApi();
  const { signedIn } = useSession();
  return useQuery({ queryKey: queryKeys.addresses, enabled: signedIn, queryFn: () => listAddresses(api) });
}

export function useCoupons() {
  const api = useApi();
  const { signedIn } = useSession();
  return useQuery({ queryKey: queryKeys.coupons, enabled: signedIn, queryFn: () => listCoupons(api) });
}

/** Every page of 내 예약, newest first as the server sends them. */
export function useBookings() {
  const api = useApi();
  const { signedIn } = useSession();
  return useInfiniteQuery({
    queryKey: queryKeys.bookings,
    enabled: signedIn,
    initialPageParam: null as string | null,
    queryFn: ({ pageParam }) => listBookings(api, pageParam),
    getNextPageParam: (last) => last.next,
    select: (data) => data.pages.flatMap((p) => p.items),
  });
}

export function useBooking(id: string | null | undefined) {
  const api = useApi();
  return useQuery({
    queryKey: queryKeys.booking(id ?? ''),
    enabled: !!id,
    queryFn: () => getBooking(api, id ?? ''),
  });
}

export function useThreads() {
  const api = useApi();
  const { signedIn } = useSession();
  return useQuery({
    queryKey: [...queryKeys.chat, 'threads'],
    enabled: signedIn,
    queryFn: async () => (await listThreads(api)).items,
  });
}

import { QueryClient, useQuery } from '@tanstack/react-query';
import { Platform } from 'react-native';

import { createApi, isApiError, secureKeyStore, Session, unwrap, useApi } from '@uzipsa/api';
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

export const createQueryClient = () =>
  new QueryClient({ defaultOptions: { queries: { retry: 2, staleTime: 60_000 }, mutations: { retry: 0 } } });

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

export interface ContentItem {
  id: string;
  kind: string;
  link?: string | null;
  image_url?: string | null;
  title: Record<string, string> | string;
  body?: { text?: Record<string, string> | string; link?: unknown; card?: { label?: unknown; value?: unknown } };
  created_at?: string;
}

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

export function useContent(kind: 'banner' | 'notice' | 'news' | 'tip') {
  const api = useApi();
  return useQuery({
    queryKey: ['content', kind],
    // The spec does not list /v1/content's `kind` parameter yet (spec gap, plan §4.1): typed loosely until it does.
    queryFn: () => unwrap<ContentItem[]>(api.client.GET('/v1/content', { params: { query: { kind } as never } })),
  });
}

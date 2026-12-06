import { QueryClient } from '@tanstack/react-query';
import { Platform } from 'react-native';

import { createApi, secureKeyStore, Session } from '@uzipsa/api';

/**
 * API origin: EXPO_PUBLIC_API_BASE at build time, the install's work host (team routes answer only there). Read as
 * `process.env.EXPO_PUBLIC_API_BASE` literally: the bundler inlines only that exact form, so a `process.env` passed
 * through a parameter stayed empty in exported and release bundles.
 */
export function apiBase(fromEnv: string | undefined = process.env.EXPO_PUBLIC_API_BASE): string {
  if (!fromEnv) throw new Error('EXPO_PUBLIC_API_BASE is not set');
  return fromEnv.replace(/\/+$/, '');
}

export const createTeamApi = () => createApi({ baseUrl: apiBase(), session: new Session(secureKeyStore, 'team') });

export const createQueryClient = () =>
  new QueryClient({ defaultOptions: { queries: { retry: 2, staleTime: 30_000 }, mutations: { retry: 0 } } });

/** The phone's name in the office's approval list, e.g. "android 34". */
export const deviceLabel = () => `${Platform.OS} ${String(Platform.Version)}`;

/** Query keys of the team screens. */
export const teamKeys = {
  all: ['team'] as const,
  me: ['team', 'me'] as const,
  jobs: (from: string, to: string) => ['team', 'jobs', from, to] as const,
  job: (id: string) => ['team', 'job', id] as const,
  devices: ['team', 'devices'] as const,
  worker: ['team', 'worker'] as const,
  stats: (from: string, to: string) => ['team', 'stats', from, to] as const,
  chat: ['team', 'chat'] as const,
  chatMessages: ['team', 'chat', 'messages'] as const,
  notices: ['team', 'notices'] as const,
};

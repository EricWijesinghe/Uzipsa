import { useQueryClient } from '@tanstack/react-query';
import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { AppState, StyleSheet, View } from 'react-native';

import { isApiError, Realtime, useApi, useSession, type Api } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { TeamOffline, type OfflineState, type PhotoFiles, type Sql } from '@uzipsa/offline';
import { light, space, TextButton } from '@uzipsa/ui';

import { teamKeys } from './api';
import { Card, FadeIn, T } from './kit';
import { bannerLine } from './progress';

/** How often a phone with work still queued (or no signal) tries again. */
export const RETRY_EVERY_MS = 30_000;
const IDLE: OfflineState = { queued: 0, photos: 0, blocked: false, online: true, conflicts: 0 };

interface Offline {
  team: TeamOffline | null;
  state: OfflineState;
}

const OfflineContext = createContext<Offline>({ team: null, state: IDLE });
export const useOffline = () => useContext(OfflineContext);

export interface OfflineDeps {
  /** The encrypted store (SQLCipher on the phone). */
  open: () => Promise<Sql>;
  files: PhotoFiles;
  /** The live socket; null in tests. */
  live: (api: Api) => Realtime | null;
}

/** Native defaults, loaded lazily so tests never touch the native modules. */
/* eslint-disable @typescript-eslint/no-require-imports */
const nativeDeps = (): OfflineDeps => ({
  open: () =>
    (require('@uzipsa/offline/src/secure-db') as typeof import('@uzipsa/offline/src/secure-db')).openSecureDb(),
  files: (require('@uzipsa/offline/src/files') as typeof import('@uzipsa/offline/src/files')).deviceFiles,
  live: (api) => new Realtime(api),
});
/* eslint-enable @typescript-eslint/no-require-imports */

/**
 * The signed-in leader's offline engine: the encrypted job store, the outbox and photo queue, and the live socket.
 * Every run (socket event, reconnect, foreground, retry tick) refreshes the team screens. Sign-out wipes the store.
 */
export function OfflineProvider({ children, deps }: { children: ReactNode; deps?: OfflineDeps }) {
  const api = useApi();
  const queryClient = useQueryClient();
  const { signedIn, role, subject } = useSession();
  const [value, setValue] = useState<Offline>({ team: null, state: IDLE });
  const leader = signedIn && role === 'pro';

  useEffect(() => {
    if (!leader || !subject) return;
    const d = deps ?? nativeDeps();
    let live = true;
    let team: TeamOffline | null = null;
    const offs: (() => void)[] = [];
    void d
      .open()
      .then(async (sql) => {
        if (!live) return;
        const t = new TeamOffline({ api, sql, files: d.files });
        team = t;
        // Before anything shows or sends: a store another leader left on this phone is wiped.
        await t.claim(subject);
        if (!live) return;
        offs.push(
          t.subscribe((state) => {
            setValue({ team: t, state });
            void queryClient.invalidateQueries({ queryKey: teamKeys.all });
          }),
        );
        const socket = d.live(api);
        if (socket) {
          offs.push(t.bind(socket));
          socket.connect();
          offs.push(() => socket.disconnect());
          // A phone in the pocket closes its socket, so the server pushes (FCM) instead of counting it online until the
          // ping times out; back in the foreground it reconnects and resyncs.
          const app = AppState.addEventListener('change', (s) => {
            if (s === 'active') socket.reconnect();
            else if (s === 'background') socket.disconnect();
          });
          offs.push(() => app.remove());
        }
        const tick = setInterval(() => void t.run(), RETRY_EVERY_MS);
        offs.push(() => clearInterval(tick));
        setValue({ team: t, state: IDLE });
        void t.run();
      })
      .catch(() => undefined); // no store (SQLCipher missing): the app still works online, nothing is kept
    return () => {
      live = false;
      offs.forEach((off) => off());
      setValue({ team: null, state: IDLE });
      // Signed out (or another account): nothing of this crew's day stays on the phone.
      if (team && api.session.snapshot().subject !== subject) void team.clear();
    };
  }, [leader, subject, api, queryClient, deps]);

  return <OfflineContext.Provider value={value}>{children}</OfflineContext.Provider>;
}

/** The online answer, or the store's copy while the phone has no signal (no answer at all, status 0). */
export async function orStored<T>(load: () => Promise<T>, stored: () => Promise<T | null>): Promise<T> {
  try {
    return await load();
  } catch (e) {
    const copy = isApiError(e) && e.status === 0 ? await stored() : null;
    if (copy) return copy;
    throw e;
  }
}

/** "오프라인 – N건 대기": shown while actions or photos wait, with a retry when the queue paused on a refusal. */
export function OfflineBanner() {
  const { team, state } = useOffline();
  const { t } = useT();
  const line = bannerLine(state);
  if (!line && !state.blocked && state.conflicts === 0) return null;
  const retry = async () => {
    await team?.outbox.unblock();
    await team?.run();
  };
  return (
    <FadeIn>
      <Card style={s.banner}>
        <View style={s.grow}>
          {line ? <T weight="700">{t(line.key, { count: line.count })}</T> : null}
          {state.blocked ? <T color={light.inkSoft}>{t('tmBlocked')}</T> : null}
          {state.conflicts > 0 ? <T color={light.inkSoft}>{t('tmConflict')}</T> : null}
        </View>
        {state.blocked ? <TextButton label={t('tmRetrySend')} onPress={() => void retry()} /> : null}
      </Card>
    </FadeIn>
  );
}

const s = StyleSheet.create({
  banner: { flexDirection: 'row', alignItems: 'center', gap: space.sm, backgroundColor: light.surfaceHigh },
  grow: { flex: 1, gap: space.xs },
});

import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, screen, waitFor } from '@testing-library/react-native';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { renderRouter } from 'expo-router/testing-library';
import { Text } from 'react-native';

import { ApiProvider, memoryKeyStore, type KeyStore } from '@uzipsa/api';
import { fakeApi } from '@uzipsa/api/src/testing';

import { redirectSystemPath } from '../app/+native-intent';
import { allowsCleartext, buildConfig, storeBuildNumber, updatesConfig } from '../app.config';
import firebaseJson from '../firebase.json';
import type { LegacySessionNative } from '../modules/legacy-session/src';
import { migrateLegacySession, MIGRATED_FLAG } from '../src/legacy';
import { BANNER_MS, NativeServices } from '../src/native';
import { fetchUpdate } from '../src/ota';
import { WEB_BASE, WEB_PAY_RETURN } from '../src/pay';
import { PENDING_KEY } from '../src/pending';
import { dropPushToken, pushHref, savePushToken } from '../src/push-token';
import { callsTo } from './harness';

type Listener = (m: { data?: Record<string, unknown>; notification?: { title?: string; body?: string } }) => void;
const fcm = {
  opened: null as Listener | null,
  message: null as Listener | null,
  refresh: null as ((t: string) => void) | null,
  initial: null as Parameters<Listener>[0] | null,
  token: 'fcm-1',
};

jest.mock('@react-native-firebase/messaging', () => ({
  getMessaging: () => ({}),
  getToken: async () => fcm.token,
  requestPermission: async () => 1,
  getInitialNotification: async () => fcm.initial,
  onNotificationOpenedApp: (_m: unknown, l: Listener) => ((fcm.opened = l), () => (fcm.opened = null)),
  onMessage: (_m: unknown, l: Listener) => ((fcm.message = l), () => (fcm.message = null)),
  onTokenRefresh: (_m: unknown, l: (t: string) => void) => ((fcm.refresh = l), () => (fcm.refresh = null)),
}));

/** The 1.6.x app's secure storage as the native reader sees it; `locked` makes reads fail like a locked iPhone. */
function legacyStore(seed: Record<string, string>) {
  const data = new Map(Object.entries(seed));
  const state = { locked: false, reads: 0 };
  const native: LegacySessionNative = {
    read: async (keys) => {
      state.reads += 1;
      if (state.locked) throw new Error('keychain read failed with status -25308');
      return Object.fromEntries(keys.flatMap((k) => (data.has(k) ? [[k, data.get(k) as string]] : [])));
    },
    remove: async (keys) => keys.forEach((k) => data.delete(k)),
    ensureChannel: async () => undefined,
  };
  return { native, data, state };
}

const OLD = { 'customer.refresh': 'old-r', 'customer.role': 'customer', 'customer.subject': 'u1' };

describe('carrying the 1.6.x sign-in over (B3)', () => {
  it('moves the session under the same names, removes the old copy and sets the flag', async () => {
    const legacy = legacyStore(OLD);
    const store = memoryKeyStore();
    const order: string[] = [];
    const watched: KeyStore = { ...store, set: async (k, v) => (order.push(k), store.set(k, v)) };
    expect(await migrateLegacySession(legacy.native, watched)).toBe('done');
    expect(store.data.get('customer.refresh')).toBe('old-r');
    expect(store.data.get('customer.subject')).toBe('u1');
    expect(store.data.get(MIGRATED_FLAG)).toBe('1');
    expect(legacy.data.size).toBe(0);
    // Refresh token after role and subject, as Session.save writes them.
    expect(order.indexOf('customer.refresh')).toBeGreaterThan(order.indexOf('customer.subject'));
  });

  it('runs once: with the flag set nothing is read again', async () => {
    const legacy = legacyStore(OLD);
    const store = memoryKeyStore({ [MIGRATED_FLAG]: '1' });
    expect(await migrateLegacySession(legacy.native, store)).toBe('already');
    expect(legacy.state.reads).toBe(0);
    expect(store.data.has('customer.refresh')).toBe(false);
  });

  it('a locked keychain is "try again", never "signed out": no flag, nothing removed, done after unlock', async () => {
    const legacy = legacyStore(OLD);
    const store = memoryKeyStore();
    legacy.state.locked = true;
    expect(await migrateLegacySession(legacy.native, store)).toBe('retry');
    expect(store.data.size).toBe(0);
    expect(legacy.data.size).toBe(3);
    legacy.state.locked = false;
    expect(await migrateLegacySession(legacy.native, store)).toBe('done');
    expect(store.data.get('customer.refresh')).toBe('old-r');
  });

  it('keeps a sign-in this app already holds and still removes the old token', async () => {
    const legacy = legacyStore(OLD);
    const store = memoryKeyStore({ 'customer.refresh': 'new-r', 'customer.subject': 'u2' });
    expect(await migrateLegacySession(legacy.native, store)).toBe('done');
    expect(store.data.get('customer.refresh')).toBe('new-r');
    expect(store.data.get('customer.subject')).toBe('u2');
    expect(legacy.data.has('customer.refresh')).toBe(false);
  });

  it('nothing stored, or half a session, means a normal sign-in; the flag is still set', async () => {
    const seeds: Record<string, string>[] = [{}, { 'customer.refresh': 'old-r', 'customer.role': 'customer' }];
    for (const seed of seeds) {
      const store = memoryKeyStore();
      expect(await migrateLegacySession(legacyStore(seed).native, store)).toBe('done');
      expect(store.data.has('customer.refresh')).toBe(false);
      expect(store.data.get(MIGRATED_FLAG)).toBe('1');
    }
  });

  it('carries an unconfirmed payment for the same member, and drops a malformed one', async () => {
    const pay = JSON.stringify({ checkout: 'c1', payment: 'p1', user: 'u1' });
    const store = memoryKeyStore();
    await migrateLegacySession(legacyStore({ ...OLD, 'pay.pending': pay }).native, store);
    expect(JSON.parse(store.data.get(PENDING_KEY) ?? '')).toEqual({
      checkout: 'c1',
      payment: 'p1',
      booking: '',
      subject: 'u1',
    });
    for (const bad of ['{', JSON.stringify({ checkout: 'c1' })]) {
      const other = memoryKeyStore();
      await migrateLegacySession(legacyStore({ 'pay.pending': bad }).native, other);
      expect(other.data.has(PENDING_KEY)).toBe(false);
    }
  });

  it('a write failure is "try again" for the caller and leaves the flag unset', async () => {
    const store = memoryKeyStore();
    const failing: KeyStore = { ...store, set: async () => Promise.reject(new Error('keychain')) };
    await expect(migrateLegacySession(legacyStore(OLD).native, failing)).rejects.toThrow('keychain');
    expect(store.data.has(MIGRATED_FLAG)).toBe(false);
  });

  it('without the native module (web, tests) there is nothing to carry', async () => {
    expect(await migrateLegacySession(null, memoryKeyStore())).toBe('already');
  });
});

describe('push routes and token', () => {
  it('opens the booking, else the chat thread of the message (JSON text or object)', () => {
    expect(pushHref({ booking_id: 'b1', message: '{"thread_id":"t1"}' })).toBe('/booking/b1');
    expect(pushHref({ message: '{"thread_id":"t1"}' })).toBe('/chat/t1');
    expect(pushHref({ message: { thread_id: 't2' } })).toBe('/chat/t2');
    expect(pushHref({ booking_id: '', message: 'not json' })).toBeNull();
    expect(pushHref({ message: '{"thread_id":""}' })).toBeNull();
    expect(pushHref({ message: 'null' })).toBeNull();
    expect(pushHref(undefined)).toBeNull();
  });

  it('registers the token and removes it on sign-out; offline sign-out still goes ahead', async () => {
    const { api, calls } = fakeApi((c) => (c.method === 'POST' ? { body: {} } : { status: 503 }));
    await dropPushToken(api); // nothing registered yet
    expect(calls).toHaveLength(0);
    await savePushToken(api, 't1');
    expect(callsTo(calls, 'POST', '/v1/me/push-token')[0]?.body).toEqual({ token: 't1', platform: 'ios' });
    await expect(dropPushToken(api)).resolves.toBeUndefined();
    expect(callsTo(calls, 'DELETE', '/v1/me/push-token')[0]?.body).toEqual({ token: 't1' });
    await dropPushToken(api);
    expect(callsTo(calls, 'DELETE', '/v1/me/push-token')).toHaveLength(1);
  });
});

describe('native services', () => {
  beforeEach(() => {
    fcm.initial = null;
    fcm.token = 'fcm-1';
  });

  /**
   * The root layout's place for the services, over a fake server; `signedIn` stores a session first, `overseas` is the
   * member's optional overseas transfer consent (FCM).
   */
  async function mount(signedIn: boolean, overseas = true) {
    const { api, calls } = fakeApi((c) =>
      c.path === '/v1/me/consents'
        ? {
            body: {
              items: [{ kind: 'overseas_transfer', granted: overseas }],
              version: 'v',
              reconsent_required: false,
            },
          }
        : { body: {} },
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    if (signedIn) await api.session.save({ access_token: 'a', refresh_token: 'r', role: 'customer', subject: 's' });
    const Layout = () => (
      <ApiProvider api={api}>
        <QueryClientProvider client={queryClient}>
          <Stack screenOptions={{ headerShown: false }} />
          <NativeServices />
        </QueryClientProvider>
      </ApiProvider>
    );
    const view = await renderRouter(
      {
        _layout: Layout,
        index: () => <Text>home</Text>,
        'booking/[id]': () => <Text>booking screen</Text>,
        'chat/[threadId]': () => <Text>chat screen</Text>,
      },
      { initialUrl: '/' },
    );
    return { calls, path: () => view.getPathname() };
  }

  it('signed in: registers the token and again when it changes', async () => {
    const { calls } = await mount(true);
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/me/push-token')).toHaveLength(1));
    await act(async () => fcm.refresh?.('fcm-2'));
    await waitFor(() => expect(callsTo(calls, 'POST', '/v1/me/push-token')[1]?.body).toMatchObject({ token: 'fcm-2' }));
  });

  it('without the overseas transfer consent: no permission prompt and no token (the server would send none)', async () => {
    const asked = jest.spyOn(
      jest.requireMock<{ requestPermission: () => Promise<number> }>('@react-native-firebase/messaging'),
      'requestPermission',
    );
    const { calls } = await mount(true, false);
    await waitFor(() => expect(callsTo(calls, 'GET', '/v1/me/consents')).toHaveLength(1));
    await act(async () => undefined);
    expect(asked).not.toHaveBeenCalled();
    expect(callsTo(calls, 'POST', '/v1/me/push-token')).toHaveLength(0);
    asked.mockRestore();
  });

  it('signed out: no token is sent', async () => {
    const { calls } = await mount(false);
    await act(async () => undefined);
    expect(callsTo(calls, 'POST', '/v1/me/push-token')).toHaveLength(0);
  });

  it('a push while open shows a banner that opens its screen', async () => {
    const { path } = await mount(true);
    await act(async () =>
      fcm.message?.({ notification: { title: '결제 요청', body: '견적이 도착했어요' }, data: { booking_id: 'b1' } }),
    );
    expect(screen.getByText('견적이 도착했어요')).toBeTruthy();
    await fireEvent.press(screen.getByText('결제 요청'));
    await waitFor(() => expect(path()).toBe('/booking/b1'));
    expect(screen.queryByText('견적이 도착했어요')).toBeNull();
  });

  it('a tap on a notification opens its screen', async () => {
    const { path } = await mount(false);
    await act(async () => fcm.opened?.({ data: { message: '{"thread_id":"t9"}' } }));
    await waitFor(() => expect(path()).toBe('/chat/t9'));
  });

  it('the banner goes away by itself; data-only pushes show none', async () => {
    await mount(false);
    jest.useFakeTimers();
    try {
      await act(async () => fcm.message?.({ data: { booking_id: 'b1' } }));
      expect(screen.queryByRole('button')).toBeNull();
      await act(async () => fcm.message?.({ notification: { body: '알림' } }));
      expect(screen.getByText('알림')).toBeTruthy();
      await act(async () => jest.advanceTimersByTime(BANNER_MS));
      expect(screen.queryByText('알림')).toBeNull();
    } finally {
      jest.useRealTimers();
    }
  });

  it('the notification that launched the app opens its screen', async () => {
    fcm.initial = { data: { booking_id: 'b7' } };
    const { path } = await mount(false);
    await waitFor(() => expect(path()).toBe('/booking/b7'));
  });
});

describe('OTA check on foreground', () => {
  const updates = (over: Record<string, unknown> = {}) =>
    ({
      isEnabled: true,
      checkForUpdateAsync: async () => ({ isAvailable: true }),
      fetchUpdateAsync: async () => ({ isNew: true }),
      ...over,
    }) as unknown as Parameters<typeof fetchUpdate>[0];

  it('downloads a newer bundle for the next launch', async () => {
    expect(await fetchUpdate(updates())).toBe(true);
    expect(await fetchUpdate(updates({ checkForUpdateAsync: async () => ({ isAvailable: false }) }))).toBe(false);
  });

  it('off in dev builds; a 404 after a server rollback or a bad signature keeps the running bundle', async () => {
    expect(await fetchUpdate(updates({ isEnabled: false }))).toBe(false);
    expect(await fetchUpdate(updates({ checkForUpdateAsync: async () => Promise.reject(new Error('404')) }))).toBe(
      false,
    );
    expect(await fetchUpdate(updates({ fetchUpdateAsync: async () => Promise.reject(new Error('signature')) }))).toBe(
      false,
    );
  });
});

describe('app config (update path)', () => {
  const store = {
    EAS_BUILD_PROFILE: 'production',
    BUILD_NUMBER: '472300',
    EXPO_PUBLIC_API_BASE: 'https://api.uzipsa.example/',
    UPDATES_CERT: 'certs/updates.pem',
  };

  it('B1: the build number is build-number.py output (or its formula on the EAS build server), never made up', () => {
    expect(storeBuildNumber({ BUILD_NUMBER: '472300' })).toBe(472300);
    expect(storeBuildNumber({})).toBeUndefined();
    // build-number.py: (now - 2026-01-01Z) // 60
    const at = (iso: string) => storeBuildNumber({ EAS_BUILD_PROFILE: 'production' }, Date.parse(iso));
    expect(at('2026-01-01T00:01:59Z')).toBe(1);
    expect(at('2026-11-29T09:00:00Z')).toBe(478_620);
    expect(storeBuildNumber({ EAS_BUILD_PROFILE: 'production', BUILD_NUMBER: '472300' }, 0)).toBe(472300);
    for (const bad of ['0', '-1', '1.5', 'abc', '2100000001'])
      expect(() => storeBuildNumber({ BUILD_NUMBER: bad })).toThrow();
    const c = buildConfig(store);
    expect(c.android?.versionCode).toBe(472300);
    expect(c.ios?.buildNumber).toBe('472300');
  });

  it('keeps the store identity: same ids, team, no keychain group, push entitlement', () => {
    const c = buildConfig({});
    expect(c.android?.package).toBe('kr.co.uzipsa.customer');
    expect(c.ios?.bundleIdentifier).toBe('kr.co.uzipsa.customer');
    expect(c.ios?.appleTeamId).toBe('283BFNU8GR');
    expect(c.ios?.entitlements).toEqual({ 'aps-environment': 'production' });
    expect(c.scheme).toEqual(['uzipsa', 'uzipsapay']);
    expect(c.runtimeVersion).toEqual({ policy: 'fingerprint' });
    expect(c.android?.adaptiveIcon?.backgroundColor).toBe('#3575E8'); // middle of the 2026-12-03 icon gradient
  });

  it('serves the web build under /app, where the Toss page sends web customers back', () => {
    const base = (buildConfig({}).experiments as { baseUrl?: string } | undefined)?.baseUrl;
    expect(base).toBe(WEB_BASE);
    expect(WEB_PAY_RETURN).toBe(`${base}/pay-return`);
  });

  it('plain http only for a non-store build pointed at an http server', () => {
    expect(allowsCleartext({ EXPO_PUBLIC_API_BASE: 'http://10.0.2.2:8080' })).toBe(true);
    expect(allowsCleartext({ EXPO_PUBLIC_API_BASE: 'https://uzipsa.co.kr' })).toBe(false);
    expect(allowsCleartext({})).toBe(false);
    expect(allowsCleartext({ ...store, EXPO_PUBLIC_API_BASE: 'http://api.test' })).toBe(false);
  });

  it('app name translations are per platform (flat keys break the Android release lint)', () => {
    for (const locale of Object.values(buildConfig({}).locales ?? {}))
      expect(Object.keys(locale as object).sort()).toEqual(['android', 'ios']);
  });

  it('B2: FCM default channel is the 1.6.x id', () => {
    expect(firebaseJson['react-native'].messaging_android_notification_channel_id).toBe('malkkeum_default');
  });

  it('D5 = A: signed updates from the install server; off without it, refused for a store build', () => {
    expect(updatesConfig(store)).toEqual({
      enabled: true,
      url: 'https://api.uzipsa.example/v1/app-updates/manifest',
      checkAutomatically: 'ON_LOAD',
      fallbackToCacheTimeout: 0,
      codeSigningCertificate: 'certs/updates.pem',
      codeSigningMetadata: { keyid: 'main', alg: 'rsa-v1_5-sha256' },
    });
    expect(updatesConfig({ EXPO_PUBLIC_API_BASE: 'http://10.0.2.2:8080' })).toEqual({ enabled: false });
    expect(() => updatesConfig({ ...store, UPDATES_CERT: '' })).toThrow('UPDATES_CERT');
    expect(() => updatesConfig({ ...store, EXPO_PUBLIC_API_BASE: 'http://api.test' })).toThrow('https');
    expect(() => updatesConfig({ ...store, UPDATES_CERT: 'C:\\keys\\updates.pem' })).toThrow('relative');
    expect(() => updatesConfig({ ...store, UPDATES_CERT: '/tmp/updates.pem' })).toThrow('relative');
  });
});

describe('links', () => {
  it('the card-app return keeps the payment screen; other links open as usual', () => {
    expect(redirectSystemPath({ path: 'uzipsapay://card?x=1', initial: false })).toBeNull();
    expect(redirectSystemPath({ path: 'uzipsapay://', initial: true })).toBe('/');
    expect(redirectSystemPath({ path: 'uzipsa://booking/b1', initial: false })).toBe('uzipsa://booking/b1');
  });
  it('a link from outside never opens a payment screen', () => {
    for (const path of [
      'uzipsa://pay/confirm?checkout=x&payment=y',
      'uzipsa://pay/confirm',
      '/pay/ck1',
      'uzipsa:///pay',
    ]) {
      expect(redirectSystemPath({ path, initial: false })).toBe('/');
    }
    expect(redirectSystemPath({ path: 'uzipsa://payments', initial: false })).toBe('uzipsa://payments');
    expect(redirectSystemPath({ path: 'uzipsa://more/payments', initial: false })).toBe('uzipsa://more/payments');
  });
});

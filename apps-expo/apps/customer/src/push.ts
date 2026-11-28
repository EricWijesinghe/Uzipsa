import {
  getInitialNotification,
  getMessaging,
  getToken,
  onMessage,
  onNotificationOpenedApp,
  onTokenRefresh,
  requestPermission,
} from '@react-native-firebase/messaging';
import { PermissionsAndroid, Platform } from 'react-native';

import type { Api } from '@uzipsa/api';

import { LegacySession } from '../modules/legacy-session/src';
import { pushHref, savePushToken } from './push-token';

/**
 * The 1.6.x app's channel id, also in firebase.json (FCM's default channel): Android keeps the user's settings for
 * this app's notifications under it (update-path doc §5, B2).
 */
const CHANNEL = 'malkkeum_default';
const CHANNEL_NAME = '우집사';

export interface PushMessage {
  title: string;
  body: string;
  href: string | null;
}

/**
 * Notification channel, taps and foreground messages; runs once at start, signed in or not. A tap that opened the app
 * and a tap while it runs both go to `onOpen`. Android shows nothing for a push while the app is open, iOS shows
 * nothing either by default, so foreground pushes go to `onForeground` for the in-app banner. Returns the unsubscribe.
 */
export function startPush(onOpen: (href: string) => void, onForeground: (m: PushMessage) => void): () => void {
  const messaging = getMessaging();
  void LegacySession?.ensureChannel(CHANNEL, CHANNEL_NAME).catch(() => undefined); // only the channel name is lost
  const open = (data: Record<string, unknown> | undefined) => {
    const href = pushHref(data);
    if (href) onOpen(href);
  };
  const offOpened = onNotificationOpenedApp(messaging, (m) => open(m.data));
  const offMessage = onMessage(messaging, (m) => {
    const n = m.notification;
    if (n?.title || n?.body) onForeground({ title: n.title ?? '', body: n.body ?? '', href: pushHref(m.data) });
  });
  void getInitialNotification(messaging)
    .then((m) => open(m?.data))
    .catch(() => undefined); // no launch tap to follow
  return () => {
    offOpened();
    offMessage();
  };
}

/**
 * After sign-in: asks for permission, registers the FCM token (on iOS too; the server sends through FCM only) and
 * re-registers when it changes. Push must never break the app: a refusal or a missing token only means no push.
 */
export function registerPush(api: Api): () => void {
  const messaging = getMessaging();
  let active = true;
  const save = (token: string) => {
    if (active) void savePushToken(api, token).catch(() => undefined); // retried on the next start
  };
  void (async () => {
    try {
      await requestPermission(messaging);
      if (Platform.OS === 'android' && Number(Platform.Version) >= 33) {
        await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
      }
      save(await getToken(messaging));
    } catch {
      // see above
    }
  })();
  const offRefresh = onTokenRefresh(messaging, save);
  return () => {
    active = false;
    offRefresh();
  };
}

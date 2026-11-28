import { Platform } from 'react-native';

import { deletePushToken, registerPushToken, type Api } from '@uzipsa/api';

let registered: string | null = null;

/** Links this phone's FCM token to the signed-in account (an upsert on the server; safe to repeat). */
export async function savePushToken(api: Api, token: string): Promise<void> {
  await registerPushToken(api, token, Platform.OS === 'ios' ? 'ios' : 'android');
  registered = token;
}

/**
 * Unlinks the token before sign-out, while the session can still call the server. Best effort: offline, the sign-out
 * still happens and the next sign-in on this phone re-links the token to whoever signs in.
 */
export async function dropPushToken(api: Api): Promise<void> {
  const token = registered;
  if (!token) return;
  registered = null;
  try {
    await deletePushToken(api, token);
  } catch {
    // see above
  }
}

/**
 * Where a tapped push opens, from the server's notify payload: `booking_id`, or the chat `message` object (sent as
 * JSON text, FCM data values are strings) with its `thread_id`. Null = no route; the notification still showed.
 */
export function pushHref(data: Record<string, unknown> | undefined): string | null {
  const booking = data?.booking_id;
  if (typeof booking === 'string' && booking) return `/booking/${encodeURIComponent(booking)}`;
  let message = data?.message;
  if (typeof message === 'string') {
    try {
      message = JSON.parse(message);
    } catch {
      return null;
    }
  }
  const thread =
    typeof message === 'object' && message !== null ? (message as Record<string, unknown>).thread_id : null;
  return typeof thread === 'string' && thread ? `/chat/${encodeURIComponent(thread)}` : null;
}

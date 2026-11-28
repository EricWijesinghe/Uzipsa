import type { Api } from '@uzipsa/api';

/** The web app has no push (the server sends through FCM to the phone apps only). */
export interface PushMessage {
  title: string;
  body: string;
  href: string | null;
}

export const startPush = (_onOpen: (href: string) => void, _onForeground: (m: PushMessage) => void) => () => undefined;
export const registerPush = (_api: Api) => () => undefined;

import { useQuery } from '@tanstack/react-query';
import { router } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { AppState, Pressable, StyleSheet } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { getConsents, useApi, useSession } from '@uzipsa/api';
import { light, MIN_TOUCH, radii, space, Txt } from '@uzipsa/ui';

import { fetchUpdate } from './ota';
import { registerPush, startPush, type PushMessage } from './push';

export const BANNER_MS = 4000;

/**
 * Phone services under the root layout: push (taps open their screen, a push while the app is open shows a banner,
 * the token follows sign-in and the overseas transfer consent) and the OTA check on return to the foreground.
 */
export function NativeServices() {
  const api = useApi();
  const { signedIn } = useSession();
  const [banner, setBanner] = useState<PushMessage | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    const show = (m: PushMessage) => {
      if (timer.current) clearTimeout(timer.current);
      setBanner(m);
      timer.current = setTimeout(() => setBanner(null), BANNER_MS);
    };
    // The global router: a tap can arrive before any screen is focused (the notification that launched the app).
    const stop = startPush((href) => router.push(href), show);
    const foreground = AppState.addEventListener('change', (s) => {
      if (s === 'active') void fetchUpdate();
    });
    return () => {
      stop();
      foreground.remove();
      if (timer.current) clearTimeout(timer.current);
    };
  }, []);

  // FCM carries pushes abroad and the server sends none without the optional overseas transfer consent, so the OS
  // permission is asked only once the member agreed (at signup or later in 동의 관리, which refreshes this query).
  const consents = useQuery({ queryKey: ['consents'], enabled: signedIn, queryFn: () => getConsents(api) });
  const pushAllowed =
    signedIn && (consents.data?.items.some((i) => i.kind === 'overseas_transfer' && i.granted) ?? false);
  useEffect(() => (pushAllowed ? registerPush(api) : undefined), [api, pushAllowed]);

  return banner ? <PushBanner message={banner} onDone={() => setBanner(null)} /> : null;
}

function PushBanner({ message, onDone }: { message: PushMessage; onDone: () => void }) {
  const top = useSafeAreaInsets().top;
  const { href } = message;
  return (
    <Pressable
      style={[s.banner, { top: top + space.sm }]}
      accessibilityRole={href ? 'button' : 'alert'}
      accessibilityLiveRegion="polite"
      onPress={() => {
        onDone();
        if (href) router.push(href);
      }}
    >
      {message.title ? <Txt weight="700">{message.title}</Txt> : null}
      {message.body ? <Txt variant="body">{message.body}</Txt> : null}
    </Pressable>
  );
}

const s = StyleSheet.create({
  banner: {
    position: 'absolute',
    left: space.gutter,
    right: space.gutter,
    minHeight: MIN_TOUCH,
    borderRadius: radii.input,
    backgroundColor: light.surface,
    borderColor: light.line,
    borderWidth: StyleSheet.hairlineWidth,
    padding: space.lg,
    gap: space.xs,
    shadowColor: light.ink,
    shadowOpacity: 0.12,
    shadowRadius: 12,
    shadowOffset: { width: 0, height: 4 },
    elevation: 4,
  },
});

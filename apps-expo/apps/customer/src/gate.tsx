import { useRouter } from 'expo-router';
import type { ReactNode } from 'react';
import { StyleSheet, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { useApi, useSession } from '@uzipsa/api';
import { useT } from '@uzipsa/i18n';
import { PrimaryButton, Txt, light, space } from '@uzipsa/ui';

import { requireSignIn, type SignInReason } from './sign-in';

/** A tab whose content needs an account: guests get `guest` or the sign-in prompt, members get `children`. */
export function SignInGate({
  title,
  reason,
  guest,
  children,
}: {
  title: string;
  reason: SignInReason;
  guest?: ReactNode;
  children?: ReactNode;
}) {
  const { t } = useT();
  const router = useRouter();
  const api = useApi();
  const { signedIn } = useSession();
  const hint = reason === 'chat' ? t('guestReasonChat') : t('guestReasonAccount');
  return (
    <SafeAreaView edges={['top']} style={s.screen}>
      <Txt variant="headline" style={s.title}>
        {title}
      </Txt>
      {signedIn ? (
        (children ?? (
          <Txt variant="body" color={light.inkMuted} style={s.body}>
            {t('sectionSoon')}
          </Txt>
        ))
      ) : guest ? (
        guest
      ) : (
        <View style={s.body}>
          <Txt variant="body" color={light.inkSoft}>
            {hint}
          </Txt>
          <PrimaryButton label={t('cLogin')} onPress={() => void requireSignIn(router, api.session, reason)} />
        </View>
      )}
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  title: { paddingHorizontal: space.gutter, paddingTop: space.lg, paddingBottom: space.md },
  body: { paddingHorizontal: space.gutter, gap: space.lg },
});

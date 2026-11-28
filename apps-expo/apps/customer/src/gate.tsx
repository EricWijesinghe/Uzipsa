import type { ReactNode } from 'react';
import { StyleSheet } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { useSession } from '@uzipsa/api';
import { Txt, light, space } from '@uzipsa/ui';

/** A tab whose content needs an account: guests get `guest` (how it works, a way to sign in), members `children`. */
export function SignInGate({ title, guest, children }: { title: string; guest: ReactNode; children: ReactNode }) {
  const { signedIn } = useSession();
  return (
    <SafeAreaView edges={['top']} style={s.screen}>
      <Txt variant="headline" style={s.title}>
        {title}
      </Txt>
      {signedIn ? children : guest}
    </SafeAreaView>
  );
}

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: light.surface },
  title: { paddingHorizontal: space.gutter, paddingTop: space.lg, paddingBottom: space.md },
});

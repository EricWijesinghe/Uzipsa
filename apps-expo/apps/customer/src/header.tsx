import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useRouter } from 'expo-router';
import type { ReactNode } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { useT } from '@uzipsa/i18n';
import { MIN_TOUCH, Txt, light, space } from '@uzipsa/ui';

/** Back arrow, optional title, optional action on the right (c06, c07). */
export function BackHeader({ title, right, onBack }: { title?: string; right?: ReactNode; onBack?: () => void }) {
  const router = useRouter();
  const { t } = useT();
  const back = onBack ?? (() => (router.canGoBack() ? router.back() : router.replace('/')));
  return (
    <View style={s.bar}>
      <Pressable accessibilityRole="button" accessibilityLabel={t('back')} onPress={back} style={s.back} hitSlop={8}>
        <MaterialIcons name="arrow-back" size={24} color={light.ink} />
      </Pressable>
      <Txt variant="titleSmall" weight="700" style={s.title} numberOfLines={1}>
        {title ?? ''}
      </Txt>
      {right}
    </View>
  );
}

const s = StyleSheet.create({
  bar: { flexDirection: 'row', alignItems: 'center', minHeight: 56, paddingHorizontal: space.sm },
  back: { width: MIN_TOUCH, height: MIN_TOUCH, alignItems: 'center', justifyContent: 'center' },
  title: { flex: 1, marginLeft: space.xs },
});

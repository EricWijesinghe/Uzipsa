import { useLocalSearchParams, useRouter } from 'expo-router';
import { ScrollView, StyleSheet } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { groupTitle, serviceIcon } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Icon, ListRow, light } from '@uzipsa/ui';

import { useServiceGroups, useServices } from '../../src/api';
import { BackHeader } from '../../src/header';

/** Services of one home category (c06). */
export default function GroupScreen() {
  const { code } = useLocalSearchParams<{ code: string }>();
  const router = useRouter();
  const { lang, service } = useT();
  const group = useServiceGroups().data?.find((g) => g.code === code);
  const catalog = useServices().data ?? [];
  const icon = (code: string) => serviceIcon(catalog.find((sv) => sv.code === code) ?? { code });
  return (
    <SafeAreaView edges={['top']} style={s.screen}>
      <BackHeader title={group ? groupTitle(group, lang) : ''} />
      <ScrollView>
        {(group?.services ?? []).map((sv) => (
          <ListRow
            key={sv}
            leading={<Icon id={icon(sv)} size={36} />}
            title={service(sv)}
            onPress={() => router.push(`/service/${sv}`)}
          />
        ))}
      </ScrollView>
    </SafeAreaView>
  );
}

const s = StyleSheet.create({ screen: { flex: 1, backgroundColor: light.surface } });

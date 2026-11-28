import { StyleSheet, View } from 'react-native';

import { useT, type MessageKey } from '@uzipsa/i18n';
import { ListRow, Txt, light, radii, space } from '@uzipsa/ui';

import { useMe } from '../../src/api';
import { ConsultButton } from '../../src/consult';
import { useDraft } from '../../src/draft';
import { Screen, Section } from '../../src/screen';
import { useOpenChat } from '../../src/chat';

const TOOLS: readonly MessageKey[] = [
  'tool_vacuum',
  'tool_trash',
  'tool_mop',
  'tool_cloth',
  'tool_gloves',
  'tool_sponge',
  'tool_spray',
];

/** 준비물 안내 (c10): only for services that need the customer's tools. "다음" asks for the consultation. */
export default function Prep() {
  const { t } = useT();
  const name = useMe().data?.name?.trim();
  const draft = useDraft();
  const openChat = useOpenChat();
  return (
    <Screen footer={<ConsultButton />}>
      <Txt variant="headline">{name ? t('dfPrepHeader', { name }) : t('prepTitle')}</Txt>
      <Section title={t('dfPrepTools')}>
        <Txt variant="small" color={light.inkMuted}>
          {t('prepBody')}
        </Txt>
        <View style={s.tools}>
          {TOOLS.map((k) => (
            <View key={k} style={s.tool}>
              <Txt variant="label">{t(k)}</Txt>
            </View>
          ))}
        </View>
      </Section>
      <ListRow
        title={t('dfNoTools')}
        subtitle={t('dfNoToolsBody')}
        onPress={() => void openChat(draft?.service ?? 'other')}
      />
    </Screen>
  );
}

const s = StyleSheet.create({
  tools: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm },
  tool: {
    paddingHorizontal: space.md,
    paddingVertical: space.sm,
    borderRadius: radii.chip,
    backgroundColor: light.surfaceHigh,
  },
});

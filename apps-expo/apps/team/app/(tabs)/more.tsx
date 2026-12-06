import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useQuery } from '@tanstack/react-query';
import { router } from '../../src/router';
import type { ComponentProps } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';

import { myCapabilities, useApi } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { light, space } from '@uzipsa/ui';

import { teamKeys } from '../../src/api';
import { Card, FadeIn, MIN_TOUCH_FIELD, T, TeamScreen } from '../../src/kit';
import { moreRows, VAULT_ACTORS, type MoreRow } from '../../src/tabs';
import { useTeamVault } from '../../src/vault';

type Glyph = ComponentProps<typeof MaterialIcons>['name'];

const ROW: Record<MoreRow, { label: MessageKey; glyph: Glyph }> = {
  settle: { label: 'tmTabSettle', glyph: 'payments' },
  stats: { label: 'tmTabStats', glyph: 'insights' },
  notices: { label: 'tmTabNotices', glyph: 'campaign' },
  vault: { label: 'vltTeamTitle', glyph: 'vpn-key' },
};

/** 더보기: the less-used pages, each only for the ranks the server serves it to. */
export default function More() {
  const api = useApi();
  const { t } = useT();
  const me = useQuery({ queryKey: teamKeys.me, queryFn: () => myCapabilities(api) });
  const actor = me.data?.actor;
  const vault = useTeamVault(actor !== undefined && VAULT_ACTORS.includes(actor));
  return (
    <TeamScreen title={t('tabMore')}>
      <FadeIn>
        <Card style={s.list}>
          {moreRows(actor, vault.isSuccess).map((row) => (
            <Pressable
              key={row}
              accessibilityRole="button"
              accessibilityLabel={t(ROW[row].label)}
              onPress={() => router.push(`/${row}`)}
              style={s.row}
            >
              <MaterialIcons name={ROW[row].glyph} size={28} color={light.ink} />
              <View style={s.grow}>
                <T>{t(ROW[row].label)}</T>
              </View>
              <MaterialIcons name="chevron-right" size={28} color={light.inkMuted} />
            </Pressable>
          ))}
        </Card>
      </FadeIn>
    </TeamScreen>
  );
}

const s = StyleSheet.create({
  list: { paddingVertical: 0 },
  row: { flexDirection: 'row', alignItems: 'center', gap: space.md, minHeight: MIN_TOUCH_FIELD },
  grow: { flex: 1 },
});

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useRouter } from '../../src/router';
import { useState } from 'react';
import { Platform, Share, StyleSheet, View } from 'react-native';

import { exportMe, useApi } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { Hairline, PrimaryButton, Txt, light, space, useToast } from '@uzipsa/ui';

import { Screen } from '../../src/screen';

const ITEMS: readonly MessageKey[] = [
  'exportItemProfile',
  'exportItemAddresses',
  'exportItemBookings',
  'exportItemChats',
];
const CHECK = 20;
const FILE_NAME = 'my-data.json';

/** Phones get the share sheet; the web build saves the file (desktop browsers often have no share). */
async function handOver(json: string) {
  if (Platform.OS !== 'web') {
    await Share.share({ message: json });
    return;
  }
  const url = URL.createObjectURL(new Blob([json], { type: 'application/json' }));
  const a = document.createElement('a');
  a.href = url;
  a.download = FILE_NAME;
  a.click();
  URL.revokeObjectURL(url);
}

/**
 * 내 데이터 내려받기 (m06a): what the file holds and one request button; back on 계정정보 with a note after.
 * shortcut: the server answers the export at once, so the file goes straight to the share sheet (a download on the web) instead of a later
 * alert with a 7-day link; switch when the server prepares exports in the background.
 */
export default function Export() {
  const { t, brand, error } = useT();
  const api = useApi();
  const router = useRouter();
  const toast = useToast();
  const [busy, setBusy] = useState(false);

  const request = async () => {
    setBusy(true);
    try {
      const data = await exportMe(api);
      await handOver(JSON.stringify(data, null, 2));
      toast(t('exportRequested'));
      router.back();
    } catch (e) {
      toast(error(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Screen
      title={t('pvExport')}
      footer={<PrimaryButton label={t('exportRequest')} busy={busy} onPress={() => void request()} />}
    >
      <Txt color={light.inkSoft}>{t('exportIntro', { brand })}</Txt>
      <View style={s.items}>
        {ITEMS.map((k) => (
          <View key={k} style={s.item}>
            <MaterialIcons name="check" size={CHECK} color={light.brand} style={s.icon} />
            <Txt style={s.grow}>{t(k)}</Txt>
          </View>
        ))}
      </View>
      <Hairline />
      <Txt variant="small" color={light.inkMuted}>
        {t('exportNote')}
      </Txt>
    </Screen>
  );
}

const s = StyleSheet.create({
  items: { gap: space.sm },
  item: { flexDirection: 'row', alignItems: 'flex-start', gap: space.sm },
  icon: { marginTop: 1 },
  grow: { flex: 1 },
});

import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Pressable, StyleSheet, Switch, View } from 'react-native';

import {
  approveTeamDevice,
  logout,
  myCapabilities,
  teamDevices,
  teamWorkerMe,
  useApi,
  type TeamDevice,
} from '@uzipsa/api';
import { LANG_NAMES, switchLang, useT } from '@uzipsa/i18n';
import { ErrorRetry, light, MIN_TOUCH, space, StatusPill, useToast } from '@uzipsa/ui';
import { GlassDialog } from '@uzipsa/ui/src/glass';

import { teamKeys } from '../../src/api';
import { AppLockCard } from '../../src/lock';
import { BigButton, Busy, Card, FadeIn, SoftButton, T, TeamScreen } from '../../src/kit';
import { appStore, LANG_KEY, useGlassPref } from '../../src/store';

/** Who is signed in, the bound phone and any phone waiting to take over, the language and glass switches and sign-out. */
export default function Me() {
  const api = useApi();
  const queryClient = useQueryClient();
  const showToast = useToast();
  const { t, error, lang } = useT();
  const { glass, setGlass } = useGlassPref();
  const me = useQuery({ queryKey: teamKeys.me, queryFn: () => myCapabilities(api) });
  const worker = me.data?.actor === 'worker';
  const record = useQuery({ queryKey: teamKeys.worker, queryFn: () => teamWorkerMe(api), enabled: worker });
  const devices = useQuery({ queryKey: teamKeys.devices, queryFn: () => teamDevices(api) });
  const [asking, setAsking] = useState<TeamDevice | null>(null);
  const signOut = async () => {
    await logout(api);
    queryClient.clear();
  };
  const move = useMutation({
    mutationFn: (d: TeamDevice) => approveTeamDevice(api, d.id, appStore()),
    // The sign-in moved to the new phone and the server ended this one's session: sign out here too.
    onSuccess: async () => {
      setAsking(null);
      await signOut();
    },
    onError: (e) => showToast(error(e)),
  });
  const role = worker ? t('tmWorker') : t('tmLeader');

  return (
    <TeamScreen title={t('tmTabMe')} onRefresh={() => void devices.refetch()} refreshing={devices.isRefetching}>
      <FadeIn style={s.stack}>
        <Card>
          {/* A leader has no worker record to name them: the role once, not "팀장 / 팀장". */}
          <T variant="title">{record.data?.name || role}</T>
          {record.data?.name ? <T color={light.inkSoft}>{role}</T> : null}
          {record.data ? (
            <FadeIn>
              <StatusPill
                tone={record.data.approved ? 'paid' : 'consult'}
                label={record.data.approved ? t('tmApproved') : t('tmNotApproved')}
              />
            </FadeIn>
          ) : null}
          {worker ? (
            <FadeIn>
              <T color={light.inkMuted}>{t('tmWorkerJobsSoon')}</T>
            </FadeIn>
          ) : null}
        </Card>
        <Card>
          <T variant="label" color={light.inkMuted}>
            {t('tmDevices')}
          </T>
          {(devices.data ?? []).map((d) =>
            d.status === 'active' ? (
              <FadeIn key={d.id} style={s.row}>
                <T>{d.label || '-'}</T>
                <StatusPill tone="paid" label={t('tmDeviceInUse')} />
              </FadeIn>
            ) : (
              <FadeIn key={d.id} style={s.stack}>
                <T weight="700">{`${t('tmDeviceWaiting')} · ${d.label || '-'}`}</T>
                <BigButton label={t('tmDeviceMove')} onPress={() => setAsking(d)} />
              </FadeIn>
            ),
          )}
          {devices.isPending ? <Busy /> : null}
          {devices.isError ? (
            <FadeIn>
              <ErrorRetry
                message={error(devices.error)}
                retryLabel={t('retry')}
                onRetry={() => void devices.refetch()}
              />
            </FadeIn>
          ) : null}
        </Card>
        <AppLockCard />
        <Card>
          {/* One tap switches every screen; the value is named in its own language so either reader finds it. */}
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${t('moreLanguage')}, ${LANG_NAMES[lang]}`}
            onPress={() => void switchLang(appStore(), LANG_KEY, lang === 'ko' ? 'en' : 'ko')}
            style={[s.row, s.tap]}
          >
            <T>{t('moreLanguage')}</T>
            <T weight="700" color={light.brand}>
              {LANG_NAMES[lang]}
            </T>
          </Pressable>
        </Card>
        <Card>
          <View style={s.row}>
            <View style={s.grow}>
              <T>{t('tmGlass')}</T>
              <T variant="small" color={light.inkMuted}>
                {t('tmGlassHint')}
              </T>
            </View>
            <Switch value={glass} onValueChange={setGlass} accessibilityLabel={t('tmGlass')} />
          </View>
        </Card>
        <SoftButton label={t('tmSignOut')} onPress={() => void signOut()} />
      </FadeIn>
      <GlassDialog
        visible={asking !== null}
        title={t('tmDeviceMove')}
        body={t('tmDeviceMoveAsk')}
        confirmLabel={t('tmDeviceMove')}
        cancelLabel={t('tmCancel')}
        busy={move.isPending}
        onConfirm={() => {
          if (asking) move.mutate(asking);
        }}
        onCancel={() => setAsking(null)}
      />
    </TeamScreen>
  );
}

const s = StyleSheet.create({
  stack: { gap: space.md },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.sm },
  grow: { flex: 1, gap: space.xs },
  tap: { minHeight: MIN_TOUCH },
});

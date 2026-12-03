// 설정 마법사 (developer): how far the service setup is, the store-build notice, the uptime heartbeat, app links, the
// domain with its work host, and the Toss payout switch. The business profile, the service keys, payment methods and
// the review account stay in 설정 (screens/settings.tsx). Ported from the previous console (setup.dart and the
// setup_* cards). Every save is the developer's, with the password asked again.

import { useState } from 'react';
import { Linking, StyleSheet, View } from 'react-native';

import { adminSetup, useApi, type Json } from '@uzipsa/api';
import {
  ackStoreBuild,
  appLinks,
  heartbeatArg,
  lines,
  putAppLinks,
  setPayoutSwitch,
  verifyAppLinks,
  type AppLinksInput,
} from '@uzipsa/api/src/dev';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import {
  PrimaryButton,
  SecondaryButton,
  StatusPill,
  TextButton,
  Txt,
  light,
  radii,
  space,
  useFill,
  useToast,
} from '@uzipsa/ui';
import { duration, transition, useGlass } from '@uzipsa/ui/src/glass';

import { Card, LabeledField, Loaded, Muted, Reveal, Screen, str, ToggleRow, useAdmin, useRun } from '../../kit';
import { V1_CARDS } from '../../screens/integration-card';
import { DevHostCard } from './devhost';
import { DomainCard } from './domains';
import { seoulStamp, useJob } from './server';

export default function SetupWizardScreen() {
  const setup = useAdmin(['setup'], adminSetup);
  return (
    <Screen>
      <Loaded query={setup}>
        {(d) => (
          <>
            <Progress d={d} />
            <Reveal show={!!d.store_build}>
              {d.store_build ? <StoreBuildCard data={d.store_build as Json} /> : null}
            </Reveal>
            <HeartbeatCard configured={d.heartbeat_configured === true} />
            <AppLinksSection />
            <DomainCard business={(d.business ?? {}) as Json} />
            <DevHostCard />
            <PayoutSwitchCard on={payoutOn(d.payout_toss_switch)} />
          </>
        )}
      </Loaded>
    </Screen>
  );
}

/** `{on}` saved, or `{env}`: TOSS_PAYOUTS_ENABLED on the server turns payouts on whatever the saved switch says. */
export const payoutOn = (v: unknown) => {
  const o = (v ?? {}) as Json;
  return o.on === true || o.env === true;
};

/** Steps done of the steps there are: the business name, each service card 설정 shows (Toss counts once). */
export function setupProgress(d: Json): { done: number; total: number } {
  const cards = ((d.integrations ?? []) as Json[]).filter((c) => V1_CARDS.includes(str(c.code)));
  const done = cards.filter((c) => c.configured === true).length + (((d.business ?? {}) as Json).name ? 1 : 0);
  return { done, total: cards.length + 1 };
}

function Progress({ d }: { d: Json }) {
  const { t } = useT();
  const { fill } = useFill();
  const { reduceMotion } = useGlass();
  const { done, total } = setupProgress(d);
  const part = total === 0 ? 0 : done / total;
  return (
    <Card
      title={done === total ? t('cSetupAllDone') : t('cSetupTitle')}
      right={<Txt variant="label">{t('cSetupProgress', { done: String(done), total: String(total) })}</Txt>}
    >
      <View style={s.track} accessibilityRole="progressbar" accessibilityValue={{ min: 0, max: total, now: done }}>
        <View
          style={[s.bar, reduceMotion ? null : BAR_MOVE, { transform: [{ scaleX: part }], backgroundColor: fill }]}
        />
      </View>
      <Reveal show={d.dev_mode === true}>
        <Txt color={light.danger}>{t('cSetupDevMode')}</Txt>
      </Reveal>
      <Muted>{t('devSetupMore')}</Muted>
    </Card>
  );
}

// ---- 스토어 앱 빌드 ----

const STORE_ITEMS: Record<string, MessageKey> = {
  name: 'cRbStoreItemName',
  icon: 'cRbStoreItemIcon',
  color: 'cRbStoreItemColor',
  app_ids: 'cRbStoreItemAppIds',
  domain: 'cRbStoreItemDomain',
};

export const storeChanged = (t: T, changed: unknown) => {
  const items = Array.isArray(changed)
    ? changed.map((c) => (STORE_ITEMS[str(c)] ? t(STORE_ITEMS[str(c)]!) : str(c)))
    : [];
  return items.length === 0 ? t('cRbStoreNone') : t('cRbStoreChanged', { items: items.join(', ') });
};

function StoreBuildCard({ data }: { data: Json }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [url, setUrl] = useState(str(data.build_url));
  const [more, setMore] = useState(false);
  const changed = Array.isArray(data.changed) ? data.changed : [];
  const https = /^https:\/\/\S+$/.test(url.trim());
  return (
    <Card
      title={t('cRbStoreTitle')}
      right={
        <StatusPill
          tone={changed.length === 0 ? 'paid' : 'consult'}
          label={changed.length === 0 ? t('hjStateOk') : t('hjStateCheck')}
        />
      }
    >
      <Muted>{t('cRbStoreBody')}</Muted>
      <Txt>{storeChanged(t, data.changed)}</Txt>
      {data.acked_at ? <Muted>{t('cRbStoreLastAck', { date: seoulStamp(str(data.acked_at)) })}</Muted> : null}
      <LabeledField
        label={t('cRbStoreBuildUrl')}
        value={url}
        onChangeText={setUrl}
        inputMode="url"
        autoCapitalize="none"
      />
      <View style={s.row}>
        <SecondaryButton label={t('cRbStoreOpen')} onPress={() => void Linking.openURL(url.trim())} disabled={!https} />
        <SecondaryButton
          label={t('cRbStoreAck')}
          onPress={() => void run(() => ackStoreBuild(api, url.trim()), { done: 'cRbStoreAcked' })}
          disabled={busy}
        />
      </View>
      <TextButton label={t(more ? 'devShowLess' : 'devShowMore')} onPress={() => setMore(!more)} />
      <Reveal show={more}>
        <View style={s.block}>
          <Txt variant="label">{t('cRbStoreBuildTimeTitle')}</Txt>
          <Muted>{t('cRbStoreBuildTimeList')}</Muted>
          <Txt variant="label">{t('cRbStoreOutsideTitle')}</Txt>
          <Muted>{t('cRbStoreOutsideList')}</Muted>
        </View>
      </Reveal>
    </Card>
  );
}

// ---- 업타임 하트비트 ----

function HeartbeatCard({ configured }: { configured: boolean }) {
  const { t } = useT();
  const { queue, busy } = useJob();
  const [url, setUrl] = useState('');
  const [invalid, setInvalid] = useState(false);
  const save = async (raw: string) => {
    const arg = heartbeatArg(raw);
    setInvalid(arg === null);
    if (arg && (await queue('heartbeat', arg))) setUrl('');
  };
  return (
    <Card
      title={t('oHeartbeat')}
      right={
        <StatusPill
          tone={configured ? 'paid' : 'consult'}
          label={configured ? t('cSetupConnected') : t('cSetupNotConnected')}
        />
      }
    >
      <Muted>{configured ? t('oHeartbeatOn') : t('cRbHeartbeatOff')}</Muted>
      <LabeledField
        label={t('cRbHeartbeatUrl')}
        value={url}
        onChangeText={setUrl}
        inputMode="url"
        autoCapitalize="none"
        hint={invalid ? t('cRbHeartbeatInvalid') : undefined}
      />
      <View style={s.row}>
        <SecondaryButton label={t('save')} onPress={() => void save(url)} disabled={busy} />
        <Reveal show={configured}>
          <TextButton label={t('cRbOff')} onPress={() => void save('off')} disabled={busy} />
        </Reveal>
      </View>
    </Card>
  );
}

// ---- 앱 링크 ----

function AppLinksSection() {
  const q = useAdmin(['app-links'], appLinks);
  return <Loaded query={q}>{(d) => <AppLinksCard initial={d} />}</Loaded>;
}

const joined = (v: unknown) => (Array.isArray(v) ? v.map(str).join('\n') : '');

export function appLinksBody(f: { certs: string; team: string; packages: string; bundles: string }): AppLinksInput {
  const team = f.team.trim();
  return {
    android_cert_sha256: lines(f.certs),
    apple_team_id: team === '' ? null : team,
    android_packages: lines(f.packages),
    ios_bundle_ids: lines(f.bundles),
  };
}

function AppLinksCard({ initial }: { initial: Json }) {
  const { t, error } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [form, setForm] = useState({
    certs: joined(initial.android_cert_sha256),
    team: str(initial.apple_team_id),
    packages: joined(initial.android_packages),
    bundles: joined(initial.ios_bundle_ids),
  });
  const [checked, setChecked] = useState<Json | null>(null);
  const set = (k: keyof typeof form) => (v: string) => {
    setForm({ ...form, [k]: v });
    setChecked(null);
  };
  const check = async () => {
    try {
      setChecked(await verifyAppLinks(api, appLinksBody(form)));
      toast(t('cAppLinkChecked'));
    } catch (e) {
      toast(error(e));
    }
  };
  const android = checked?.assetlinks != null;
  const ios = checked?.aasa != null;
  return (
    <Card title={t('cAppLinkTitle')}>
      <Muted>{t('cAppLinkHint')}</Muted>
      <Muted>{initial.source === 'database' ? t('cAppLinkSourceDb') : t('cAppLinkSourceEnv')}</Muted>
      <LabeledField
        label={t('cAppLinkAndroidLabel')}
        hint={t('cAppLinkAndroidHint')}
        value={form.certs}
        onChangeText={set('certs')}
        multiline
        autoCapitalize="none"
      />
      <LabeledField
        label={t('cAppLinkTeamLabel')}
        value={form.team}
        onChangeText={set('team')}
        autoCapitalize="characters"
      />
      <LabeledField
        label={t('cRbAndroidPackages')}
        hint={t('cRbAppIdsHint')}
        value={form.packages}
        onChangeText={set('packages')}
        multiline
        autoCapitalize="none"
      />
      <LabeledField
        label={t('cRbIosBundles')}
        value={form.bundles}
        onChangeText={set('bundles')}
        multiline
        autoCapitalize="none"
      />
      <Reveal show={checked !== null}>
        <View style={s.block}>
          <Txt>{android ? t('cAppLinkAndroidOn') : t('cAppLinkAndroidOff')}</Txt>
          <Txt>{ios ? t('cAppLinkIosOn') : t('cAppLinkIosOff')}</Txt>
          {!android || !ios ? <Muted>{t('cAppLinkNone')}</Muted> : null}
        </View>
      </Reveal>
      <View style={s.row}>
        <SecondaryButton label={t('cAppLinkCheck')} onPress={() => void check()} />
        <PrimaryButton
          compact
          label={t('save')}
          onPress={() => void run(() => putAppLinks(api, appLinksBody(form)), { done: 'cSaved' })}
          disabled={busy}
        />
      </View>
    </Card>
  );
}

// ---- 토스 지급대행 스위치 ----

function PayoutSwitchCard({ on }: { on: boolean }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const flip = (v: boolean) => void run(() => setPayoutSwitch(api, v), { done: v ? 'cRbPayoutOn' : 'cRbPayoutOff' });
  return (
    <Card>
      <ToggleRow
        label={t('cRbPayoutSwitch')}
        hint={t('cRbPayoutSwitchHint')}
        value={on}
        onChange={flip}
        disabled={busy}
      />
    </Card>
  );
}

// Scaled, not resized: the bar's growth never lays the page out again (design spec §0 rule 4).
const BAR_MOVE = transition(['transform'], duration.long);

const s = StyleSheet.create({
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: space.sm, alignItems: 'center' },
  block: { gap: space.xs },
  track: { height: 10, borderRadius: radii.pill, backgroundColor: light.line, overflow: 'hidden' },
  bar: { height: 10, width: '100%', borderRadius: radii.pill, transformOrigin: 'left' },
});

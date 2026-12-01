// 팀 앱 기기 (M3.1, admins only, feature.team_app): the phone each team leader and worker is signed in on, and new
// phones waiting to take over. The office approves a new phone (a lost or replaced one) or ends a phone, each with the
// password again (step-up). The developer also switches the team app's store-review login here.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  adminTeamDevices,
  approveTeamDeviceOffice,
  deleteTeamReview,
  isApiError,
  putTeamReview,
  revokeTeamDevice,
  useApi,
  type Json,
} from '@uzipsa/api';
import { phoneDigits } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { FilterChips, light, SecondaryButton, space, StatusPill, TextButton, Txt, useToast } from '@uzipsa/ui';

import { Card, LabeledField, Loaded, Muted, Screen, str, useAdmin, useRun } from '../kit';

type Show = 'pending' | 'all';

/** One row's text: who, their number, the phone's model and since when. */
export function deviceLine(t: T, row: Json, lang: string): string {
  const at = row.approved_at ?? row.created_at;
  const day = typeof at === 'string' ? new Date(at).toLocaleDateString(lang === 'ko' ? 'ko-KR' : 'en-US') : '';
  const role = row.actor_kind === 'pro' ? t('tmLeader') : t('tmWorker');
  return t('tdLine', {
    name: str(row.name) || '-',
    role,
    phone: str(row.phone),
    label: str(row.label) || '-',
    date: day,
  });
}

export default function TeamDevicesScreen() {
  const { t } = useT();
  const [show, setShow] = useState<Show>('pending');
  const rows = useAdmin(['team-devices', show], (a) => adminTeamDevices(a, show));
  const features = useAdmin(['features'], adminFeatures);
  return (
    <Screen>
      <Card title={t('tdTitle')}>
        <Muted>{t('tdHint')}</Muted>
        <FilterChips
          inset={0}
          value={show}
          onChange={setShow}
          options={[
            { key: 'pending', label: t('tdShowPending') },
            { key: 'all', label: t('tdShowAll') },
          ]}
        />
        <Loaded query={rows}>
          {(list) =>
            list.length === 0 ? (
              <Muted>{show === 'pending' ? t('tdEmptyPending') : t('tdEmpty')}</Muted>
            ) : (
              <>
                {list.map((row) => (
                  <DeviceRow key={str(row.id)} row={row} />
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
      {features.data?.viewer_is_developer === true ? <TeamReviewCard /> : null}
    </Screen>
  );
}

function DeviceRow({ row }: { row: Json }) {
  const { t, lang } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const pending = row.status === 'pending';
  const deviceId = str(row.id);
  return (
    <View style={s.row}>
      <View style={s.text}>
        <Txt>{deviceLine(t, row, lang)}</Txt>
        <StatusPill tone={pending ? 'consult' : 'paid'} label={pending ? t('tdWaiting') : t('tmDeviceInUse')} />
      </View>
      <View style={s.buttons}>
        {pending ? (
          <SecondaryButton
            label={t('tdApprove')}
            disabled={busy}
            onPress={() => void run(() => approveTeamDeviceOffice(api, deviceId), { done: 'tdApproved' })}
          />
        ) : null}
        <TextButton
          label={pending ? t('tdDecline') : t('tdRevoke')}
          color={light.danger}
          disabled={busy}
          onPress={() => void run(() => revokeTeamDevice(api, deviceId), { done: 'tdRevoked' })}
        />
      </View>
    </View>
  );
}

/** Developer only: a fixed phone and code that sign app reviewers in as the demo crew (demo jobs only). */
function TeamReviewCard() {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [phone, setPhone] = useState('');
  const [code, setCode] = useState('');
  const save = () => {
    if (!/^\d{6}$/.test(code) || phoneDigits(phone).length < 9) return toast(t('cInvalidValue'));
    void run(() => putTeamReview(api, { phone: phoneDigits(phone), code }), {
      done: 'cSetupSaved',
      failure: (e) => (isApiError(e, 'phone_in_use') ? t('cReviewPhoneInUse') : null),
    });
  };
  return (
    <Card title={t('tdReviewTitle')}>
      <Muted>{t('tdReviewHint')}</Muted>
      <LabeledField label={t('cReviewPhone')} value={phone} onChangeText={setPhone} keyboardType="phone-pad" />
      <LabeledField
        label={t('cReviewCode')}
        value={code}
        onChangeText={setCode}
        keyboardType="number-pad"
        maxLength={6}
      />
      <View style={s.buttons}>
        <SecondaryButton label={t('cReviewEnable')} onPress={save} disabled={busy} />
        <TextButton
          label={t('cSetupClear')}
          color={light.danger}
          disabled={busy}
          onPress={() => void run(() => deleteTeamReview(api), { done: 'cSetupSaved' })}
        />
      </View>
    </Card>
  );
}

const s = StyleSheet.create({
  row: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: space.md,
    paddingVertical: space.sm,
  },
  text: { flex: 1, minWidth: 220, gap: space.xs },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
});

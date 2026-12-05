// 직원: each staff member as a card. Invite (code by SMS or shown once to hand over), password reset by code,
// switch off and on. The owner leaves only by handing the role over, so the owner card has no switch.
// Resets of admins and the owner ask for the password again (the server's step-up).

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  inviteStaff,
  resetStaffMfa,
  resetStaffPassword,
  setStaffActive,
  staffList,
  useApi,
  type Json,
} from '@uzipsa/api';
import { isMobile, phoneDigits } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { FilterChips, PrimaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import {
  Card,
  DialogScroll,
  LabeledField,
  Loaded,
  Muted,
  Screen,
  str,
  useAdmin,
  useDevLock,
  useRun,
  useWide,
} from '../kit';
import { AccessReviewView } from './access-review';
import { StaffAccessSheet } from './staff-access';
import { RadioRow } from './table';

type Channel = 'sms' | 'copy';

/**
 * "상담원 · 초대 대기 중": roles in faint text, never a status colour (design x02). The developer's account (the server's
 * rank) reads only "개발자 · 최고 관리자", without the owner or admin tag its stored row carries.
 */
export function staffLine(t: T, s: Json): string {
  if (s.rank === 'developer') return t('cRoleDeveloper');
  return [
    s.is_owner === true ? t('oaOwnerBadge') : '',
    s.role === 'admin' ? t('cRoleAdmin') : t('cRoleConsultant'),
    s.invited === true ? t('cStaffInvitePending') : '',
    s.active !== true && s.invited !== true && s.is_owner !== true ? t('cStaffInactive') : '',
  ]
    .filter(Boolean)
    .join(' · ');
}

export interface InviteForm {
  name: string;
  email: string;
  phone: string;
  role: 'consultant' | 'admin';
  channel: Channel;
}

/** Invite body; null when a field is missing or the phone is not a mobile number. */
export function inviteBody(f: InviteForm) {
  const email = f.email.trim();
  if (f.name.trim() === '' || !/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email) || !isMobile(f.phone)) return null;
  return { name: f.name.trim(), email, phone: phoneDigits(f.phone), role: f.role, channel: f.channel };
}

export default function StaffScreen() {
  const { t } = useT();
  const staff = useAdmin(['staff'], staffList);
  const [inviting, setInviting] = useState(false);
  const [resetting, setResetting] = useState<Json | null>(null);
  const [code, setCode] = useState<string | null>(null);
  const invitingHeld = useHeld(inviting || null);
  const resettingHeld = useHeld(resetting);
  // The dialog unmounts after its exit fade, so the one-time code does not stay in its held content.
  const codeHeld = useHeld(code);
  // 접근 점검: with the switch on, or for the developer's preview (the switch's self-test) while it is off.
  const features = useAdmin(['features'], adminFeatures).data;
  const reviewOpen = features?.features?.access_review === true || features?.viewer_is_developer === true;
  const [tab, setTab] = useState<'staff' | 'review'>('staff');
  const tabs = reviewOpen ? (
    <FilterChips
      inset={0}
      options={[
        { key: 'staff' as const, label: t('arTabStaff') },
        { key: 'review' as const, label: t('arTab') },
      ]}
      value={tab}
      onChange={setTab}
    />
  ) : null;
  if (reviewOpen && tab === 'review')
    return (
      <Screen>
        {tabs}
        <AccessReviewView />
      </Screen>
    );
  return (
    <Screen>
      {tabs}
      <View style={s.end}>
        <PrimaryButton compact label={t('cStaffInvite')} onPress={() => setInviting(true)} />
      </View>
      <Loaded query={staff}>
        {(rows) => (
          <>
            {rows.map((m) => (
              <StaffCard key={str(m.id)} m={m} onReset={() => setResetting(m)} />
            ))}
          </>
        )}
      </Loaded>
      {invitingHeld ? <InviteDialog visible={inviting} onClose={() => setInviting(false)} onCode={setCode} /> : null}
      {resettingHeld ? (
        <ResetDialog
          key={str(resettingHeld.id)}
          visible={resetting !== null}
          m={resettingHeld}
          onClose={() => setResetting(null)}
          onCode={setCode}
        />
      ) : null}
      {codeHeld !== null ? (
        <GlassDialog
          key={codeHeld}
          visible={code !== null}
          title={t('cStaffCodeTitle')}
          body={t('cStaffCodeBody')}
          confirmLabel={t('ok')}
          cancelLabel={t('close')}
          onConfirm={() => setCode(null)}
          onCancel={() => setCode(null)}
        >
          <Txt variant="headline" selectable accessibilityLabel={t('cStaffCodeTitle')}>
            {codeHeld}
          </Txt>
        </GlassDialog>
      ) : null}
    </Screen>
  );
}

/** Codes and on/off for this row: an admin's are the developer's (nobody acts on their own rank or above). */
export const staffActionsOpen = (m: Json, devLock: boolean) => m.role !== 'admin' || !devLock;

function StaffCard({ m, onReset }: { m: Json; onReset: () => void }) {
  const { t } = useT();
  const devLock = useDevLock();
  const api = useApi();
  const { run, busy } = useRun();
  const [confirmOff, setConfirmOff] = useState(false);
  const [confirmMfa, setConfirmMfa] = useState(false);
  const [managing, setManaging] = useState(false);
  const managingHeld = useHeld(managing || null, 'bottom');
  // Only the developer clears someone's sign-in factors (no admin self-escalation; the server checks it too).
  const features = useAdmin(['features'], adminFeatures).data;
  const developer = features?.viewer_is_developer === true;
  // The developer's own account offers its actions to the developer alone, also before the switches load.
  const open = staffActionsOpen(m, devLock) && (m.rank !== 'developer' || developer);
  // 계정 관리: with account control on, or for the developer's preview (the switch's self-test) while it is off.
  const accountControl = features?.features?.account_control === true;
  const manage = (accountControl || developer) && m.is_owner !== true && m.invited !== true;
  const active = m.active === true;
  const wide = useWide();
  const resetMfa = async () => {
    const ok = await run(() => resetStaffMfa(api, str(m.id)), { done: 'cDone' });
    if (ok !== undefined) setConfirmMfa(false);
  };
  const toggle = async (on: boolean) => {
    const ok = await run(() => setStaffActive(api, str(m.id), on), { done: 'cDone' });
    if (ok !== undefined) setConfirmOff(false);
  };
  const actions = !open ? null : (
    <View style={s.actions}>
      {active && manage ? <TextButton label={t('accManage')} onPress={() => setManaging(true)} /> : null}
      {active ? <TextButton label={t('cStaffReset')} onPress={onReset} /> : null}
      {active && developer && m.invited !== true ? (
        <TextButton label={t('mfReset')} onPress={() => setConfirmMfa(true)} disabled={busy} />
      ) : null}
      {m.invited === true ? (
        <TextButton label={t('cStaffInviteResend')} onPress={onReset} />
      ) : m.is_owner !== true ? (
        <TextButton
          label={t(active ? 'cDeactivate' : 'cActivate')}
          onPress={() => (active ? setConfirmOff(true) : void toggle(true))}
          disabled={busy}
        />
      ) : null}
    </View>
  );
  return (
    <Card>
      {/* Name with the role in faint text, the email under it; actions centred on the pair. */}
      <View style={s.head}>
        <View style={s.who}>
          <View style={s.nameRow}>
            <Txt
              variant="titleSmall"
              weight="700"
              accessibilityRole="header"
              color={active || m.invited === true ? light.ink : light.inkMuted}
            >
              {str(m.name) || str(m.email)}
            </Txt>
            <Muted>{staffLine(t, m)}</Muted>
          </View>
          <Muted>{str(m.email)}</Muted>
        </View>
        {wide ? actions : null}
      </View>
      {wide ? null : actions}
      <GlassDialog
        visible={confirmOff}
        title={t('cDeactivate')}
        body={str(m.name)}
        confirmLabel={t('cDeactivate')}
        danger
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setConfirmOff(false)}
        onConfirm={() => void toggle(false)}
      />
      <GlassDialog
        visible={confirmMfa}
        title={t('mfReset')}
        body={t('mfResetBody')}
        confirmLabel={t('mfReset')}
        danger
        cancelLabel={t('cancel')}
        busy={busy}
        onCancel={() => setConfirmMfa(false)}
        onConfirm={() => void resetMfa()}
      />
      {managingHeld ? (
        <StaffAccessSheet
          m={m}
          visible={managing}
          onClose={() => setManaging(false)}
          developer={developer}
          mfaReset={!developer && accountControl && m.role !== 'admin'}
        />
      ) : null}
    </Card>
  );
}

function ChannelChips({ value, onChange }: { value: Channel; onChange: (c: Channel) => void }) {
  const { t } = useT();
  return (
    <FilterChips
      inset={0}
      options={[
        { key: 'sms' as Channel, label: t('cStaffChannelSms') },
        { key: 'copy' as Channel, label: t('cStaffChannelCopy') },
      ]}
      value={value}
      onChange={onChange}
    />
  );
}

/** After a code is issued: show it once when handed back, else confirm the text message. */
function useCodeReply(onCode: (code: string) => void) {
  const { t } = useT();
  const toast = useToast();
  return (reply: Json | undefined) => {
    if (!reply) return false;
    if (typeof reply.code === 'string') onCode(reply.code);
    else toast(t('cStaffSentSms'));
    return true;
  };
}

function InviteDialog({
  visible,
  onClose,
  onCode,
}: {
  visible: boolean;
  onClose: () => void;
  onCode: (code: string) => void;
}) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const reply = useCodeReply(onCode);
  const [f, setF] = useState<InviteForm>({ name: '', email: '', phone: '', role: 'consultant', channel: 'sms' });
  const set = (patch: Partial<InviteForm>) => setF({ ...f, ...patch });
  const send = async () => {
    const body = inviteBody(f);
    if (!body) return toast(t('cInvalidValue'));
    if (reply(await run(() => inviteStaff(api, body)))) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('cStaffInvite')}
      confirmLabel={t('v9InviteSend')}
      cancelLabel={t('cancel')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void send()}
    >
      <DialogScroll>
        <LabeledField label={t('cName')} value={f.name} onChangeText={(name) => set({ name })} />
        <LabeledField
          label={t('cEmail')}
          value={f.email}
          onChangeText={(email) => set({ email })}
          keyboardType="email-address"
          autoCapitalize="none"
        />
        <LabeledField
          label={t('cStaffPhone')}
          value={f.phone}
          onChangeText={(phone) => set({ phone })}
          keyboardType="phone-pad"
        />
        <Txt variant="label" color={light.inkSoft}>
          {t('v9Role')}
        </Txt>
        <View>
          <RadioRow
            label={t('cRoleConsultant')}
            hint={t('v9RoleConsultantHint')}
            on={f.role === 'consultant'}
            onPress={() => set({ role: 'consultant' })}
          />
          <RadioRow
            label={t('cRoleAdmin')}
            hint={t('v9RoleAdminHint')}
            on={f.role === 'admin'}
            onPress={() => set({ role: 'admin' })}
          />
        </View>
        <ChannelChips value={f.channel} onChange={(channel) => set({ channel })} />
        <Muted>{t('v9InviteNote')}</Muted>
      </DialogScroll>
    </GlassDialog>
  );
}

function ResetDialog({
  visible,
  m,
  onClose,
  onCode,
}: {
  visible: boolean;
  m: Json;
  onClose: () => void;
  onCode: (code: string) => void;
}) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const reply = useCodeReply(onCode);
  const [channel, setChannel] = useState<Channel>('sms');
  const [phone, setPhone] = useState('');
  const needsPhone = m.has_phone !== true;
  const send = async () => {
    if (needsPhone && !isMobile(phone)) return toast(t('cInvalidValue'));
    const body = needsPhone ? { channel, phone: phoneDigits(phone) } : { channel };
    if (reply(await run(() => resetStaffPassword(api, str(m.id), body)))) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t(m.invited === true ? 'cStaffInviteResend' : 'cStaffReset')}
      body={str(m.name)}
      confirmLabel={t('cStaffSendCode')}
      cancelLabel={t('cancel')}
      busy={busy}
      onCancel={onClose}
      onConfirm={() => void send()}
    >
      <Txt variant="label" color={light.inkSoft}>
        {t('cStaffChannel')}
      </Txt>
      <ChannelChips value={channel} onChange={setChannel} />
      {needsPhone ? (
        <>
          <Muted>{t('cStaffPhoneNeeded')}</Muted>
          <LabeledField label={t('cStaffPhone')} value={phone} onChangeText={setPhone} keyboardType="phone-pad" />
        </>
      ) : null}
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  end: { alignSelf: 'flex-end' },
  actions: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  head: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  // minWidth 0: a long email wraps instead of pushing the pill past the card edge.
  who: { flex: 1, minWidth: 0, gap: 2 },
  nameRow: { flexDirection: 'row', alignItems: 'baseline', gap: space.sm, flexWrap: 'wrap' },
});

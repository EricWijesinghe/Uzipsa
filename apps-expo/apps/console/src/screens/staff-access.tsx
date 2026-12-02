// 계정 관리 (M10.1, feature.account_control): one staff member's sign-in state and the admin's actions on it. Only
// accounts below the viewer reach here (staff.tsx opens it as staffActionsOpen does); the server checks every rank.
// A temporary password is shown once in its own dialog and never kept in a query or state after it closes.

import { useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  issueTempPassword,
  resetStaffMfa,
  revokeStaffDevice,
  revokeStaffSessions,
  setStaffRole,
  staffAccess,
  staffDevices,
  unlockStaff,
  useApi,
  type Json,
  type StaffAccess,
} from '@uzipsa/api';
import type { DateLang } from '@uzipsa/domain';
import { useT, type T } from '@uzipsa/i18n';
import { TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog, GlassSheet, useHeld } from '@uzipsa/ui/src/glass';

import { Loaded, Muted, str, useAdmin, useRun } from '../kit';
import { atLabel } from './intake-card';
import { PhoneList } from './sign-in';

/** The status lines of the sheet, in reading order. */
export function accessLines(t: T, a: StaffAccess, lang: DateLang): string[] {
  return [
    a.password_breached_at ? t('brBadge') : '',
    a.locked ? t('accLocked') : '',
    a.must_change ? t('accMustChange') : '',
    a.last_login_at ? t('accLastLogin', { when: atLabel(a.last_login_at, lang) }) : t('accNeverSignedIn'),
    t('accSessions', { n: a.sessions }),
    a.failed_logins > 0 ? t('accFailed', { n: a.failed_logins }) : '',
  ].filter(Boolean);
}

type Confirm = 'temp' | 'signout' | 'role' | 'mfa';

/**
 * `developer`: the viewer is the developer (role changes are theirs). `mfaReset`: the viewer may clear this account's
 * sign-in factors here (the developer, or an admin for a consultant while account control is on).
 */
export function StaffAccessSheet({
  m,
  visible,
  onClose,
  developer,
  mfaReset,
}: {
  m: Json;
  visible: boolean;
  onClose: () => void;
  developer: boolean;
  mfaReset: boolean;
}) {
  const { t, lang } = useT();
  const api = useApi();
  const staffId = str(m.id);
  const access = useAdmin(['staff-access', staffId], (a) => staffAccess(a, staffId));
  const { run, busy } = useRun();
  const [confirm, setConfirm] = useState<Confirm | null>(null);
  const [issued, setIssued] = useState<{ password: string; expires_at: string } | null>(null);
  const issuedHeld = useHeld(issued);
  const confirmHeld = useHeld(confirm);
  const toRole = m.role === 'admin' ? 'consultant' : 'admin';
  const act = async () => {
    const which = confirm;
    if (which === 'temp') {
      const out = await run(() => issueTempPassword(api, staffId));
      if (out) setIssued(out);
      if (out) setConfirm(null);
      return;
    }
    const done =
      which === 'signout'
        ? await run(() => revokeStaffSessions(api, staffId), { done: 'cDone' })
        : which === 'role'
          ? await run(() => setStaffRole(api, staffId, toRole), { done: 'cDone' })
          : await run(() => resetStaffMfa(api, staffId), { done: 'cDone' });
    if (done !== undefined) setConfirm(null);
  };
  const confirmText: Record<Confirm, { title: string; body: string; danger: boolean }> = {
    temp: { title: t('accTempIssue'), body: t('accTempConfirm'), danger: true },
    signout: { title: t('accSignOutAll'), body: t('accSignOutAllBody'), danger: true },
    role: {
      title: t('accRole'),
      body: t('accRoleBody', { role: t(toRole === 'admin' ? 'cRoleAdmin' : 'cRoleConsultant') }),
      danger: false,
    },
    mfa: { title: t('mfReset'), body: t('mfResetBody'), danger: true },
  };
  return (
    <GlassSheet visible={visible} onClose={onClose} closeLabel={t('close')} title={t('accManage')}>
      <View style={s.body}>
        <Txt variant="titleSmall" weight="700">
          {str(m.name) || str(m.email)}
        </Txt>
        <Loaded query={access}>
          {(a) => (
            <View style={s.lines}>
              {accessLines(t, a, lang).map((line) => (
                <Muted key={line}>{line}</Muted>
              ))}
              <View style={s.actions}>
                <TextButton label={t('accTempIssue')} onPress={() => setConfirm('temp')} disabled={busy} />
                <TextButton label={t('accSignOutAll')} onPress={() => setConfirm('signout')} disabled={busy} />
                {a.locked || a.failed_logins > 0 ? (
                  <TextButton
                    label={t('accUnlock')}
                    onPress={() => void run(() => unlockStaff(api, staffId), { done: 'cDone' })}
                    disabled={busy}
                  />
                ) : null}
                {mfaReset ? (
                  <TextButton label={t('mfReset')} onPress={() => setConfirm('mfa')} disabled={busy} />
                ) : null}
                {developer ? (
                  <TextButton label={t('accRole')} onPress={() => setConfirm('role')} disabled={busy} />
                ) : null}
              </View>
            </View>
          )}
        </Loaded>
        <StaffPhones staffId={staffId} />
      </View>
      {confirmHeld ? (
        <GlassDialog
          visible={confirm !== null}
          title={confirmText[confirmHeld].title}
          body={confirmText[confirmHeld].body}
          confirmLabel={confirmText[confirmHeld].title}
          danger={confirmText[confirmHeld].danger}
          cancelLabel={t('cancel')}
          busy={busy}
          onCancel={() => setConfirm(null)}
          onConfirm={() => void act()}
        />
      ) : null}
      {issuedHeld ? (
        <TempPasswordDialog visible={issued !== null} issued={issuedHeld} onClose={() => setIssued(null)} />
      ) : null}
    </GlassSheet>
  );
}

/** M10.2: the account's console phones (feature.sign_in_choices; off, the server answers 404 and nothing shows). */
function StaffPhones({ staffId }: { staffId: string }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const phones = useAdmin(['staff-devices', staffId], (a) => staffDevices(a, staffId));
  if (!phones.isSuccess) return null;
  return (
    <View style={s.lines}>
      <Muted>{t('accPhones', { n: phones.data.devices.filter((d) => d.signed_in).length })}</Muted>
      <PhoneList
        devices={phones.data.devices}
        label={t('accPhoneRevoke')}
        busy={busy}
        onSignOut={(id) => void run(() => revokeStaffDevice(api, staffId, id), { done: 'cDone' })}
      />
    </View>
  );
}

type Clipboard = { writeText?: (text: string) => Promise<void> };
const clipboard = (): Clipboard | undefined =>
  (globalThis as { navigator?: { clipboard?: Clipboard } }).navigator?.clipboard;

/** The one showing of a temporary password: big, selectable, copyable, with its expiry. */
export function TempPasswordDialog({
  visible,
  issued,
  onClose,
}: {
  visible: boolean;
  issued: { password: string; expires_at: string };
  onClose: () => void;
}) {
  const { t, lang } = useT();
  const toast = useToast();
  const c = clipboard();
  return (
    <GlassDialog
      visible={visible}
      title={t('accTempIssue')}
      body={t('accTempBody')}
      confirmLabel={t('ok')}
      cancelLabel={t('close')}
      onConfirm={onClose}
      onCancel={onClose}
    >
      <Txt variant="headline" selectable accessibilityLabel={t('accTempIssue')}>
        {issued.password}
      </Txt>
      <Muted>{t('accTempExpires', { when: atLabel(issued.expires_at, lang) })}</Muted>
      <Txt color={light.danger}>{t('accTempOnce')}</Txt>
      {c?.writeText ? (
        <View style={s.copy}>
          <TextButton
            label={t('accCopy')}
            onPress={() => void c.writeText!(issued.password).then(() => toast(t('itkCopied')))}
          />
        </View>
      ) : null}
    </GlassDialog>
  );
}

const s = StyleSheet.create({
  body: { gap: space.md, paddingBottom: space.lg },
  lines: { gap: space.xs },
  actions: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap', marginTop: space.sm },
  copy: { alignSelf: 'flex-start' },
});

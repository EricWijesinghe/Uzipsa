// 회사 금고 (M10.4, feature.company_vault): shared logins, one-time codes, notes and documents. Everyone sees what is
// shared to them; admins add, edit and share (only to ranks below them, the server checks every rank); the developer
// rotates the vault keys. A shown secret is never kept in a query: it lives in this screen's state and is hidden
// again after REVEAL_SECONDS. Every show, copy and code is recorded on the server.

import { useEffect, useState } from 'react';
import { StyleSheet, View } from 'react-native';

import {
  adminFeatures,
  assignBoard,
  copyVaultItem,
  createVaultItem,
  deleteVaultItem,
  revealVaultItem,
  rotateVaultKeys,
  setVaultShares,
  staffList,
  updateVaultItem,
  useApi,
  useSession,
  vaultItems,
  vaultTotp,
  type VaultItem,
  type VaultItemInput,
  type VaultKind,
  type VaultShare,
} from '@uzipsa/api';
import { seoulDate } from '@uzipsa/domain';
import { useT, type MessageKey, type T } from '@uzipsa/i18n';
import { FilterChips, SecondaryButton, TextButton, Txt, light, space, useToast } from '@uzipsa/ui';
import { GlassDialog, useHeld } from '@uzipsa/ui/src/glass';

import { pickFile, saveBlob } from '../files';
import { Card, LabeledField, Loaded, Muted, Screen, ToggleRow, str, useAdmin, useRun } from '../kit';
import { isAdmin } from '../nav';

/** Seconds a shown secret stays readable before it is hidden again. */
export const REVEAL_SECONDS = 30;

export const KIND_KEYS: Record<VaultKind, MessageKey> = {
  login: 'vltKindLogin',
  totp: 'vltKindTotp',
  note: 'vltKindNote',
  document: 'vltKindDocument',
};

/** "공유 n곳" or "공유 안 함". */
export function shareSummary(t: T, shares: readonly VaultShare[] | undefined): string {
  return shares && shares.length > 0 ? t('vltSharedWith', { n: shares.length }) : t('vltNotShared');
}

/** The share list with `share` added (on) or removed (off); never a duplicate. */
export function toggleShare(shares: readonly VaultShare[], share: VaultShare, on: boolean): VaultShare[] {
  const rest = shares.filter((x) => x.scope !== share.scope || x.ref !== share.ref);
  return on ? [...rest, share] : rest;
}

const has = (shares: readonly VaultShare[], scope: VaultShare['scope'], ref: string) =>
  shares.some((x) => x.scope === scope && x.ref === ref);

type Clipboard = { writeText?: (text: string) => Promise<void> };
const clipboard = (): Clipboard | undefined =>
  (globalThis as { navigator?: { clipboard?: Clipboard } }).navigator?.clipboard;

/** A shown value and its seconds left: one tick a second, gone at 0. */
type Held<V> = { value: V; left: number } | null;
function useTicking<V>(): [Held<V>, (value: V, seconds: number) => void] {
  const [held, setHeld] = useState<Held<V>>(null);
  useEffect(() => {
    if (held === null) return undefined;
    const timer = setTimeout(() => setHeld((h) => (h && h.left > 1 ? { ...h, left: h.left - 1 } : null)), 1000);
    return () => clearTimeout(timer);
  }, [held]);
  return [held, (value, seconds) => setHeld({ value, left: Math.max(1, seconds) })];
}

function base64ToBytes(b64: string): Uint8Array<ArrayBuffer> {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function fileToBase64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]!);
  return btoa(bin);
}

type Editing = { item: VaultItem | null };

export default function VaultScreen() {
  const { t } = useT();
  const { role } = useSession();
  const admin = isAdmin(role);
  const features = useAdmin(['features'], adminFeatures);
  const developer = features.data?.viewer_is_developer === true;
  const off = features.data?.features?.company_vault !== true;
  const items = useAdmin(['vault'], (a) => vaultItems(a), !off || developer);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [sharing, setSharing] = useState<VaultItem | null>(null);
  if (features.data && off && !developer) {
    return (
      <Screen>
        <Card title={t('vltTitle')}>
          <Muted>{t('vltOff')}</Muted>
        </Card>
      </Screen>
    );
  }
  return (
    <Screen>
      <Card
        title={t('vltTitle')}
        right={admin ? <SecondaryButton label={t('vltAdd')} onPress={() => setEditing({ item: null })} /> : undefined}
      >
        <Muted>{t('vltHint')}</Muted>
        <Loaded query={items}>
          {(data) =>
            data.items.length === 0 ? (
              <Muted>{t('vltEmpty')}</Muted>
            ) : (
              <>
                {data.items.map((it) => (
                  <VaultRow
                    key={it.id}
                    item={it}
                    onEdit={admin && it.editable ? () => setEditing({ item: it }) : undefined}
                    onShare={admin && it.editable ? () => setSharing(it) : undefined}
                  />
                ))}
              </>
            )
          }
        </Loaded>
      </Card>
      {developer ? <RotateCard /> : null}
      <EditDialog editing={editing} onClose={() => setEditing(null)} />
      <ShareDialog item={sharing} developer={developer} onClose={() => setSharing(null)} />
    </Screen>
  );
}

type Shown = { secret: string } | { code: string };

function VaultRow({ item, onEdit, onShare }: { item: VaultItem; onEdit?: () => void; onShare?: () => void }) {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [held, hold] = useTicking<Shown>();
  const shown = held?.value ?? null;
  const left = held?.left ?? 0;
  const show = async () => {
    if (item.kind === 'totp') {
      const out = await run(() => vaultTotp(api, item.id));
      if (out) hold({ code: out.code }, out.expires_in);
      return;
    }
    const out = await run(() => revealVaultItem(api, item.id));
    if (!out) return;
    if (item.kind === 'document' && out.file_b64) {
      saveBlob(new Blob([base64ToBytes(out.file_b64)]), out.file_name ?? item.file_name ?? item.title);
      return;
    }
    if (out.secret !== undefined) hold({ secret: out.secret }, REVEAL_SECONDS);
  };
  const copy = async () => {
    const out = await run(() => copyVaultItem(api, item.id));
    const c = clipboard();
    if (out?.secret !== undefined && c?.writeText) await c.writeText(out.secret).then(() => toast(t('itkCopied')));
  };
  const detail = [t(KIND_KEYS[item.kind]), item.username ?? '', item.url ?? '', item.file_name ?? '']
    .filter(Boolean)
    .join(' · ');
  return (
    <View style={s.row}>
      <View style={s.text}>
        <Txt weight="700">{item.title}</Txt>
        <Muted>{onShare ? `${detail} · ${shareSummary(t, item.shares)}` : detail}</Muted>
        {shown ? (
          <View style={s.shown}>
            <Txt variant="headline" selectable accessibilityLabel={item.title}>
              {'code' in shown ? shown.code : shown.secret}
            </Txt>
            <Muted>{'code' in shown ? t('vltCodeValid', { n: left }) : t('vltHidesIn', { n: left })}</Muted>
          </View>
        ) : null}
      </View>
      <View style={s.buttons}>
        <TextButton
          label={t(item.kind === 'totp' ? 'vltShowCode' : item.kind === 'document' ? 'vltDownload' : 'vltShow')}
          disabled={busy}
          onPress={() => void show()}
        />
        {item.kind === 'login' || item.kind === 'note' ? (
          <TextButton label={t('vltCopy')} disabled={busy} onPress={() => void copy()} />
        ) : null}
        {onShare ? <TextButton label={t('vltShare')} disabled={busy} onPress={onShare} /> : null}
        {onEdit ? <TextButton label={t('vltEdit')} disabled={busy} onPress={onEdit} /> : null}
      </View>
    </View>
  );
}

function EditDialog({ editing, onClose }: { editing: Editing | null; onClose: () => void }) {
  const held = useHeld(editing);
  return held ? (
    <EditForm key={held.item?.id ?? 'new'} visible={editing !== null} item={held.item} onClose={onClose} />
  ) : null;
}

function EditForm({ visible, item, onClose }: { visible: boolean; item: VaultItem | null; onClose: () => void }) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [kind, setKind] = useState<VaultKind>(item?.kind ?? 'login');
  const [title, setTitle] = useState(item?.title ?? '');
  const [url, setUrl] = useState(item?.url ?? '');
  const [username, setUsername] = useState(item?.username ?? '');
  // The secret is typed here and sent once; an edit never shows the stored one (empty = keep it).
  const [secret, setSecret] = useState('');
  const [file, setFile] = useState<{ name: string; b64: string } | null>(null);
  const [asking, setAsking] = useState(false);
  const isNew = item === null;
  const needsSecret = isNew && kind !== 'document' && !secret;
  const needsFile = isNew && kind === 'document' && !file;
  const choose = async () => {
    const f = await pickFile('*/*');
    setFile({ name: f.name, b64: await fileToBase64(f) });
  };
  const save = async () => {
    const input: VaultItemInput = {
      title: title.trim(),
      url: kind === 'login' ? url.trim() || null : null,
      username: kind === 'login' ? username.trim() || null : null,
      ...(isNew ? { kind } : {}),
      ...(secret ? { secret } : {}),
      ...(file ? { file_b64: file.b64, file_name: file.name } : {}),
    };
    const ok = await run(() => (isNew ? createVaultItem(api, input) : updateVaultItem(api, item.id, input)), {
      done: 'vltSaved',
    });
    if (ok !== undefined) onClose();
  };
  const remove = async () => {
    if (isNew) return;
    const ok = await run(() => deleteVaultItem(api, item.id), { done: 'vltDeleted' });
    setAsking(false);
    if (ok !== undefined) onClose();
  };
  const secretLabel: MessageKey = kind === 'totp' ? 'vltSeed' : kind === 'note' ? 'vltNoteBody' : 'vltPassword';
  return (
    <>
      <GlassDialog
        visible={visible && !asking}
        title={t(isNew ? 'vltNew' : 'vltEdit')}
        confirmLabel={t('save')}
        cancelLabel={t('cancel')}
        onConfirm={() => void save()}
        onCancel={onClose}
        busy={busy}
        confirmDisabled={!title.trim() || needsSecret || needsFile}
      >
        {isNew ? (
          <FilterChips
            inset={0}
            options={(Object.keys(KIND_KEYS) as VaultKind[]).map((k) => ({ key: k, label: t(KIND_KEYS[k]) }))}
            value={kind}
            onChange={setKind}
          />
        ) : null}
        <LabeledField label={t('vltName')} value={title} onChangeText={setTitle} maxLength={100} />
        {kind === 'login' ? (
          <>
            <LabeledField label={t('vltUrl')} value={url} onChangeText={setUrl} maxLength={500} autoCapitalize="none" />
            <LabeledField
              label={t('vltUsername')}
              value={username}
              onChangeText={setUsername}
              maxLength={500}
              autoCapitalize="none"
            />
          </>
        ) : null}
        {kind === 'document' ? (
          <View style={s.file}>
            <SecondaryButton label={t('vltPickFile')} onPress={() => void choose()} />
            {file ? <Muted>{t('vltFileChosen', { name: file.name })}</Muted> : null}
          </View>
        ) : (
          <LabeledField
            label={t(secretLabel)}
            hint={isNew ? undefined : t('vltKeep')}
            value={secret}
            onChangeText={setSecret}
            secureTextEntry={kind !== 'note'}
            multiline={kind === 'note'}
            autoCapitalize="none"
            autoComplete="off"
            maxLength={4000}
          />
        )}
        {!isNew ? <TextButton label={t('vltDelete')} color={light.danger} onPress={() => setAsking(true)} /> : null}
      </GlassDialog>
      <GlassDialog
        visible={visible && asking}
        title={t('vltDelete')}
        body={t('vltDeleteBody')}
        confirmLabel={t('delete')}
        cancelLabel={t('cancel')}
        danger
        busy={busy}
        onConfirm={() => void remove()}
        onCancel={() => setAsking(false)}
      />
    </>
  );
}

function ShareDialog({
  item,
  developer,
  onClose,
}: {
  item: VaultItem | null;
  developer: boolean;
  onClose: () => void;
}) {
  const held = useHeld(item);
  return held ? (
    <ShareForm key={held.id} visible={item !== null} item={held} developer={developer} onClose={onClose} />
  ) : null;
}

/** Ranks below the viewer only: admins are offered to the developer alone; crews come from today's assign board. */
function ShareForm({
  visible,
  item,
  developer,
  onClose,
}: {
  visible: boolean;
  item: VaultItem;
  developer: boolean;
  onClose: () => void;
}) {
  const { t } = useT();
  const api = useApi();
  const { run, busy } = useRun();
  const [shares, setShares] = useState<VaultShare[]>(item.shares ?? []);
  const staff = useAdmin(['staff'], staffList);
  const board = useAdmin(['assign-board', 'vault'], (a) => assignBoard(a, seoulDate(new Date())));
  const flip = (share: VaultShare) => (on: boolean) => setShares((now) => toggleShare(now, share, on));
  const consultants = (staff.data ?? []).filter((m) => m.role === 'consultant' && m.active === true);
  const leaders = board.data?.leaders ?? [];
  const save = async () => {
    const ok = await run(() => setVaultShares(api, item.id, shares), { done: 'vltSaved' });
    if (ok !== undefined) onClose();
  };
  return (
    <GlassDialog
      visible={visible}
      title={t('vltShareTitle')}
      body={t('vltShareBody')}
      confirmLabel={t('save')}
      cancelLabel={t('cancel')}
      onConfirm={() => void save()}
      onCancel={onClose}
      busy={busy}
    >
      {developer ? (
        <ToggleRow
          label={t('vltToAdmins')}
          value={has(shares, 'role', 'admin')}
          onChange={flip({ scope: 'role', ref: 'admin' })}
        />
      ) : null}
      <ToggleRow
        label={t('vltToStaff')}
        value={has(shares, 'role', 'staff')}
        onChange={flip({ scope: 'role', ref: 'staff' })}
      />
      <ToggleRow
        label={t('vltToTeam')}
        value={has(shares, 'role', 'team')}
        onChange={flip({ scope: 'role', ref: 'team' })}
      />
      {consultants.length > 0 ? <Muted>{t('vltToPeople')}</Muted> : null}
      {consultants.map((m) => (
        <ToggleRow
          key={str(m.id)}
          label={str(m.name) || str(m.email)}
          value={has(shares, 'staff', str(m.id))}
          onChange={flip({ scope: 'staff', ref: str(m.id) })}
        />
      ))}
      {item.kind === 'login' && leaders.length > 0 ? <Muted>{t('vltToCrews')}</Muted> : null}
      {item.kind === 'login'
        ? leaders.map((l) => (
            <ToggleRow
              key={l.id}
              label={str(l.name ?? l.team_name)}
              value={has(shares, 'crew', l.id)}
              onChange={flip({ scope: 'crew', ref: l.id })}
            />
          ))
        : null}
    </GlassDialog>
  );
}

function RotateCard() {
  const { t } = useT();
  const api = useApi();
  const toast = useToast();
  const { run, busy } = useRun();
  const [asking, setAsking] = useState(false);
  const rotate = async () => {
    const out = await run(() => rotateVaultKeys(api));
    setAsking(false);
    if (out) toast(t('vltRotated', { version: out.version, items: out.items }));
  };
  return (
    <Card title={t('vltRotate')}>
      <Muted>{t('vltRotateBody')}</Muted>
      <View style={s.buttons}>
        <TextButton label={t('vltRotate')} disabled={busy} onPress={() => setAsking(true)} />
      </View>
      <GlassDialog
        visible={asking}
        title={t('vltRotate')}
        body={t('vltRotateBody')}
        confirmLabel={t('vltRotate')}
        cancelLabel={t('cancel')}
        busy={busy}
        onConfirm={() => void rotate()}
        onCancel={() => setAsking(false)}
      />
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
  shown: { gap: space.xs, marginTop: space.xs },
  buttons: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  file: { gap: space.xs, alignItems: 'flex-start' },
});

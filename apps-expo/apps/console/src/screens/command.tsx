// 검색 · 명령 (k00a): opened from the sidebar row or Ctrl K. Finds bookings (number, name, phone, address: the
// server's booking search) and menus (section names, and services as their 서비스 가격 row). A booking opens its detail
// on 예약 일정 (k07), a menu its screen. ↑↓ pick a row, Enter opens it, Esc closes.

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { router } from 'expo-router';
import { useEffect, useState } from 'react';
import { Modal, Pressable, StyleSheet, TextInput, View } from 'react-native';

import { adminBookings, adminFeatures, adminServices, useSession, type Booking } from '@uzipsa/api';
import { v1Stage, visitLabel, STAGE_KEYS } from '@uzipsa/domain';
import { useT } from '@uzipsa/i18n';
import { Icon, StatusPill, Txt, light, radii, space } from '@uzipsa/ui';
import { GlassSurface } from '@uzipsa/ui/src/glass';

import { useAdmin } from '../kit';
import { groupsFor } from '../nav';

/** Rows of each kind the window lists. */
export const COMMAND_ROWS = 5;
/** Quiet time after the last key before the booking search runs. */
const SEARCH_DELAY_MS = 250;

/** Ctrl K (⌘K on a Mac) opens the window on the web console. */
export const opensCommand = (k: { key: string; ctrlKey?: boolean; metaKey?: boolean }) =>
  (k.ctrlKey === true || k.metaKey === true) && k.key.toLowerCase() === 'k';

export interface CommandRow {
  key: string;
  href: string;
  kind: 'booking' | 'menu';
  icon: string;
  title: string;
  note: string;
  booking?: Booking;
}

/** Menu rows whose name holds the text: sections the viewer can open, then services as 서비스 가격 › name. */
export function menuRows(
  text: string,
  sections: readonly { slug: string; icon: string; name: string }[],
  services: readonly { code: string; name: string }[],
  priceRow: (name: string) => string,
  editPrice: string,
): CommandRow[] {
  const q = text.trim().toLowerCase();
  if (!q) return [];
  const hit = (name: string) => name.toLowerCase().includes(q);
  const pricing = sections.some((sct) => sct.slug === 'pricing');
  return [
    ...sections
      .filter((sct) => hit(sct.name))
      .map((sct) => ({
        key: `m:${sct.slug}`,
        href: `/${sct.slug}`,
        kind: 'menu' as const,
        icon: sct.icon,
        title: sct.name,
        note: '',
      })),
    ...(pricing ? services : [])
      .filter((sv) => hit(sv.name))
      .map((sv) => ({
        key: `p:${sv.code}`,
        href: '/pricing',
        kind: 'menu' as const,
        icon: 'c_pricing',
        title: priceRow(sv.name),
        note: editPrice,
      })),
  ].slice(0, COMMAND_ROWS);
}

export function CommandPalette({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  return (
    <Modal visible={visible} transparent animationType="fade" onRequestClose={onClose}>
      {/* Mounted per opening: each one starts empty. */}
      {visible ? <Palette onClose={onClose} /> : null}
    </Modal>
  );
}

function Palette({ onClose }: { onClose: () => void }) {
  const { t, service, lang } = useT();
  const { role } = useSession();
  const [text, setText] = useState('');
  const [q, setQ] = useState('');
  const [at, setAt] = useState(0);
  useEffect(() => {
    const timer = setTimeout(() => setQ(text.trim()), SEARCH_DELAY_MS);
    return () => clearTimeout(timer);
  }, [text]);
  const switches = useAdmin(['features'], adminFeatures).data;
  const services = useAdmin(['services'], adminServices).data ?? [];
  const found = useAdmin(['command', q], (api) => adminBookings(api, { q, limit: COMMAND_ROWS }), q !== '');
  const sections = groupsFor(role, switches?.features, switches?.viewer_is_developer === true)
    .flatMap((g) => g.sections)
    .map((sct) => ({ slug: sct.slug, icon: sct.icon, name: t(sct.label) }));
  const bookings: CommandRow[] = (q ? (found.data?.items ?? []) : []).slice(0, COMMAND_ROWS).map((b) => ({
    key: `b:${b.id}`,
    href: `/schedule?booking=${encodeURIComponent(b.id)}`,
    kind: 'booking',
    icon: `svc_${b.service_code}`,
    title: `${b.number} · ${service(b.service_code)}`,
    note: visitLabel(b.visit_date, b.start_hour, lang),
    booking: b,
  }));
  const menus = menuRows(
    text,
    sections,
    services.map((sv) => ({ code: sv.code, name: service(sv.code) })),
    (name) => t('cmdPriceRow', { service: name }),
    t('cmdEditPrice'),
  );
  const rows = [...bookings, ...menus];
  const pick = Math.min(at, Math.max(0, rows.length - 1));
  const open = (row: CommandRow | undefined) => {
    if (!row) return;
    onClose();
    router.push(row.href);
  };
  const onKey = (key: string) => {
    if (key === 'Escape') onClose();
    else if (key === 'ArrowDown') setAt(Math.min(pick + 1, rows.length - 1));
    else if (key === 'ArrowUp') setAt(Math.max(pick - 1, 0));
  };
  const list = (label: string, part: CommandRow[], offset: number) =>
    part.length === 0 ? null : (
      <>
        <Txt variant="label" color={light.inkMuted} style={s.group}>
          {label}
        </Txt>
        {part.map((row, i) => (
          <Row key={row.key} row={row} on={offset + i === pick} onPress={() => open(row)} />
        ))}
      </>
    );
  return (
    <View style={s.scrim}>
      <Pressable accessibilityLabel={t('close')} style={StyleSheet.absoluteFill} onPress={onClose} />
      <GlassSurface material="dialog" elevation="e4" style={s.window} accessibilityViewIsModal>
        <View style={s.field}>
          <MaterialIcons name="search" size={20} color={light.inkMuted} />
          <TextInput
            autoFocus
            value={text}
            onChangeText={(next) => {
              setText(next);
              setAt(0);
            }}
            placeholder={t('cmdSearch')}
            placeholderTextColor={light.inkMuted}
            accessibilityLabel={t('cmdSearch')}
            onKeyPress={(e) => onKey(e.nativeEvent.key)}
            onSubmitEditing={() => open(rows[pick])}
            style={s.input}
          />
          <Txt variant="small" color={light.inkMuted}>
            {t('cmdEsc')}
          </Txt>
        </View>
        {list(t('cmdBookings'), bookings, 0)}
        {list(t('cmdMenus'), menus, bookings.length)}
        {q && rows.length === 0 && !found.isPending ? (
          <Txt variant="small" color={light.inkMuted} style={s.hint}>
            {t('cNoResults')}
          </Txt>
        ) : null}
        <Txt variant="small" color={light.inkMuted} style={s.hint}>
          {t('cmdKeysHint')}
        </Txt>
      </GlassSurface>
    </View>
  );
}

function Row({ row, on, onPress }: { row: CommandRow; on: boolean; onPress: () => void }) {
  const { t } = useT();
  const stage = row.booking ? v1Stage(row.booking) : null;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ selected: on }}
      onPress={onPress}
      style={({ hovered }) => [s.row, on ? s.on : hovered ? s.hover : null]}
    >
      <View style={s.lead}>
        <Icon id={row.icon} size={28} />
        <Txt numberOfLines={1} style={s.cellText}>
          {row.title}
        </Txt>
      </View>
      <Txt color={light.inkMuted} numberOfLines={1} style={[s.cell, s.cellText]}>
        {row.note}
      </Txt>
      {stage ? <StatusPill tone={stage} label={t(STAGE_KEYS[stage])} /> : null}
    </Pressable>
  );
}

const s = StyleSheet.create({
  scrim: {
    flex: 1,
    alignItems: 'center',
    paddingTop: 80,
    paddingHorizontal: space.xxl,
    backgroundColor: 'rgba(23,35,44,0.4)',
  },
  window: {
    width: '100%',
    maxWidth: 600,
    gap: space.sm,
    padding: space.lg,
    borderRadius: radii.card,
    overflow: 'hidden',
  },
  field: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.sm,
    minHeight: 48,
    paddingHorizontal: space.lg,
    borderRadius: radii.input,
    borderWidth: 1.5,
    borderColor: light.fill,
    backgroundColor: light.surfaceHigh,
  },
  // The field's own ring shows focus; the browser's black outline inside the rounded field goes.
  input: { flex: 1, minHeight: 44, fontSize: 16, color: light.ink, outlineStyle: 'none' } as object,
  group: { paddingTop: space.sm, paddingHorizontal: space.xs },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.lg,
    minHeight: 52,
    paddingHorizontal: space.lg,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  on: { backgroundColor: light.primaryTint },
  hover: { backgroundColor: light.surfaceHigh },
  lead: { flex: 2, flexDirection: 'row', alignItems: 'center', gap: 10, minWidth: 0 },
  cell: { flex: 1 },
  cellText: { fontSize: 14, flexShrink: 1 },
  hint: { padding: space.xs },
});

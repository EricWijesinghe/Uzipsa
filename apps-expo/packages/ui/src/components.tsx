// Version 1 components from DODA's design guide (5-6): flat, hairlines over shadows, one primary button per screen.
// Copy comes in through props: this package does not know the language.

import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { Modal, Pressable, ScrollView, StyleSheet, View } from 'react-native';

import { PrimaryButton, TextButton } from './controls';
import { GlassToast } from './glass/inputs';
import { GlassPill } from './glass/pill';
import { useGlass } from './glass/state';
import { Icon } from './icon';
import { Txt } from './text';
import { light, MIN_TOUCH, radii, space, statusHues } from './tokens';

/** White with a thin border, pill shape. */
export function SecondaryButton({
  label,
  onPress,
  disabled = false,
  icon,
}: {
  label: string;
  onPress: () => void;
  disabled?: boolean;
  /** A small line icon before the label (18), as the design draws 주소 추가 and 사진 추가. */
  icon?: ReactNode;
}) {
  const { tier } = useGlass();
  if (tier !== 'S') return <GlassPill compact {...{ label, onPress, disabled, icon }} />;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={icon ? label : undefined}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [s.secondary, pressed ? s.pressed : null]}
    >
      {icon}
      <Txt variant="label" color={disabled ? light.inkMuted : light.ink}>
        {label}
      </Txt>
    </Pressable>
  );
}

export type StatusTone = keyof typeof statusHues;

/** Status colours appear on status pills only. */
export function StatusPill({ tone, label }: { tone: StatusTone; label: string }) {
  const hue = statusHues[tone];
  return (
    <View style={[s.pill, { backgroundColor: hue.tint }]}>
      <Txt variant="label" color={hue.text}>
        {label}
      </Txt>
    </View>
  );
}

const CHIP_HEIGHT = 36;
/**
 * Chips are drawn 36 tall inside a 44 pt pressable whose negative margin takes the extra back, so the row keeps its
 * look and the web (which ignores hitSlop) gets the full target too. The band stays inside the row's own padding.
 */
const CHIP_BAND = (MIN_TOUCH - CHIP_HEIGHT) / 2;

/**
 * One horizontally scrolling row; the selected chip gets the light tint. `inset` pads the ends: the page gutter (the
 * default) for a full-width row, 0 inside a card or dialog so the chips line up with the fields around them.
 */
export function FilterChips<K extends string>({
  options,
  value,
  onChange,
  inset = space.gutter,
  wrap = false,
}: {
  options: readonly { key: K; label: string }[];
  value: K;
  onChange: (key: K) => void;
  inset?: number;
  /** Wide screens: chips wrap onto a second line instead of running under the card edge. */
  wrap?: boolean;
}) {
  const chips = options.map((o) => {
    const on = o.key === value;
    return (
      <Pressable
        key={o.key}
        accessibilityRole="button"
        accessibilityState={{ selected: on }}
        onPress={() => onChange(o.key)}
        style={s.chipHit}
      >
        <View style={[s.chip, on ? s.chipOn : null]}>
          <Txt variant="label" color={on ? light.brand : light.inkSoft}>
            {o.label}
          </Txt>
        </View>
      </Pressable>
    );
  });
  if (wrap) return <View style={[s.chips, s.chipsWrap, { paddingHorizontal: inset }]}>{chips}</View>;
  return (
    // flexGrow 0: inside a flex column the row keeps its own height instead of sharing the free space.
    <ScrollView
      horizontal
      showsHorizontalScrollIndicator={false}
      style={s.chipsRow}
      contentContainerStyle={[s.chips, { paddingHorizontal: inset }]}
    >
      {chips}
    </ScrollView>
  );
}

/** Label on the left, value on the right (amounts, booking facts). */
export function InfoRow({ label, value, strong = false }: { label: string; value: string; strong?: boolean }) {
  return (
    <View style={s.info}>
      <Txt variant="small" color={light.inkMuted} style={s.infoLabel}>
        {label}
      </Txt>
      <Txt
        variant={strong ? 'titleSmall' : 'body'}
        weight={strong ? '700' : undefined}
        numberOfLines={2}
        style={s.infoValue}
      >
        {value}
      </Txt>
    </View>
  );
}

/** Payment request card: 1.5 px brand border, amount largest, visit line bold, small notes, one button. */
export function PayCard({
  title,
  amount,
  visit,
  notes = [],
  action,
  closedLabel,
}: {
  title: string;
  amount: string;
  visit: string;
  notes?: string[];
  /** Absent when the card cannot be paid (older, paid, closed). */
  action?: { label: string; onPress: () => void; busy?: boolean };
  closedLabel?: string;
}) {
  return (
    <View style={s.payCard}>
      <Txt variant="label" color={light.brand}>
        {title}
      </Txt>
      <Txt variant="amount">{amount}</Txt>
      <Txt variant="body" weight="700">
        {visit}
      </Txt>
      {notes.map((n) => (
        <Txt key={n} variant="small" color={light.inkMuted}>
          {n}
        </Txt>
      ))}
      {action ? <PrimaryButton label={action.label} onPress={action.onPress} busy={action.busy} /> : null}
      {!action && closedLabel ? (
        <Txt variant="label" color={light.inkMuted}>
          {closedLabel}
        </Txt>
      ) : null}
    </View>
  );
}

/** Sheet from the bottom, top radius 28. */
export function BottomSheet({
  visible,
  title,
  onClose,
  closeLabel,
  children,
}: {
  visible: boolean;
  title: string;
  onClose: () => void;
  closeLabel: string;
  children: ReactNode;
}) {
  return (
    <Modal visible={visible} transparent animationType="slide" onRequestClose={onClose}>
      <Pressable style={s.scrim} accessibilityRole="button" accessibilityLabel={closeLabel} onPress={onClose} />
      <View style={s.sheet} accessibilityViewIsModal>
        <View style={s.sheetHead}>
          <Txt variant="title">{title}</Txt>
          <TextButton label={closeLabel} onPress={onClose} color={light.inkSoft} />
        </View>
        {children}
      </View>
    </Modal>
  );
}

/** Title, one or two lines, a text cancel button and a primary button. */
export function ConfirmDialog({
  visible,
  title,
  body,
  confirmLabel,
  cancelLabel,
  onConfirm,
  onCancel,
  busy = false,
  confirmDisabled = false,
  danger = false,
  children,
}: {
  visible: boolean;
  title: string;
  body?: string;
  confirmLabel: string;
  cancelLabel: string;
  onConfirm: () => void;
  onCancel: () => void;
  busy?: boolean;
  /** Keeps the confirm button off while the dialog's own fields are invalid. */
  confirmDisabled?: boolean;
  /** Refund, delete: the confirm button in the danger red. */
  danger?: boolean;
  children?: ReactNode;
}) {
  return (
    <Modal visible={visible} transparent animationType="fade" onRequestClose={onCancel}>
      <View style={s.dialogScrim}>
        <View style={s.dialog} accessibilityViewIsModal accessibilityRole="alert">
          <Txt variant="titleSmall" weight="700">
            {title}
          </Txt>
          {body ? (
            <Txt variant="small" color={light.inkSoft}>
              {body}
            </Txt>
          ) : null}
          {children}
          <View style={s.dialogActions}>
            <TextButton label={cancelLabel} onPress={onCancel} color={light.inkSoft} disabled={busy} />
            <View style={s.grow}>
              <PrimaryButton
                label={confirmLabel}
                onPress={onConfirm}
                busy={busy}
                disabled={confirmDisabled}
                danger={danger}
              />
            </View>
          </View>
        </View>
      </View>
    </Modal>
  );
}

/** Console page header: title and a one-line hint, optional actions on the right. */
export function PageHeader({ title, hint, right }: { title: string; hint?: string; right?: ReactNode }) {
  return (
    <View style={s.pageHeader}>
      <View style={s.grow}>
        <Txt variant="headline" accessibilityRole="header">
          {title}
        </Txt>
        {hint ? (
          <Txt variant="small" color={light.inkMuted}>
            {hint}
          </Txt>
        ) : null}
      </View>
      {right}
    </View>
  );
}

/** Error card with a retry button (lists, screens). */
export function ErrorRetry({
  message,
  retryLabel,
  onRetry,
}: {
  message: string;
  retryLabel: string;
  onRetry: () => void;
}) {
  return (
    <View style={s.center} accessibilityLiveRegion="polite">
      <Txt variant="body" color={light.inkSoft} style={s.centerText}>
        {message}
      </Txt>
      <SecondaryButton label={retryLabel} onPress={onRetry} />
    </View>
  );
}

/** The three service pieces the Flutter empty state draws (left, right, front). */
const CLUSTER = ['svc_studio', 'svc_kitchen', 'svc_bathroom'] as const;

/**
 * Centred note for an empty list or pane. `art`: true draws the service cluster, an icon id draws that one piece.
 */
export function EmptyState({ message, action, art }: { message: string; action?: ReactNode; art?: true | string }) {
  return (
    <View style={[s.center, art ? s.fill : null]}>
      {art === true ? (
        <View style={s.cluster} accessible={false}>
          <View style={[s.clusterSide, { left: 0, transform: [{ rotate: '-8deg' }] }]}>
            <Icon id={CLUSTER[0]} size={64} />
          </View>
          <View style={[s.clusterSide, { right: 0, transform: [{ rotate: '8deg' }] }]}>
            <Icon id={CLUSTER[1]} size={64} />
          </View>
          <View style={s.clusterFront}>
            <Icon id={CLUSTER[2]} size={76} />
          </View>
        </View>
      ) : art ? (
        <Icon id={art} size={112} />
      ) : null}
      <Txt variant="body" color={light.inkMuted} style={s.centerText}>
        {message}
      </Txt>
      {action}
    </View>
  );
}

/** Console table row: flex cells, hairline below, optional press. */
export function DataRow({
  cells,
  onPress,
  selected = false,
}: {
  cells: readonly { text: string; flex?: number; muted?: boolean }[];
  onPress?: () => void;
  selected?: boolean;
}) {
  return (
    <Pressable
      accessibilityRole={onPress ? 'button' : undefined}
      accessibilityState={onPress ? { selected } : undefined}
      disabled={!onPress}
      onPress={onPress}
      style={({ pressed }) => [s.dataRow, selected || pressed ? s.dataRowOn : null]}
    >
      {cells.map((c, i) => (
        <View key={i} style={{ flex: c.flex ?? 1 }}>
          <Txt variant="small" color={c.muted ? light.inkMuted : light.ink} numberOfLines={1}>
            {c.text}
          </Txt>
        </View>
      ))}
    </Pressable>
  );
}

// ---- toast ----

export const TOAST_MS = 2500;
const ToastContext = createContext<(message: string) => void>(() => undefined);

/** Short message at the bottom after an action; one at a time, gone after 2.5 seconds. */
export function ToastProvider({ children }: { children: ReactNode }) {
  const [message, setMessage] = useState<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const show = useCallback((m: string) => {
    if (timer.current) clearTimeout(timer.current);
    setMessage(m);
    timer.current = setTimeout(() => setMessage(null), TOAST_MS);
  }, []);
  useEffect(
    () => () => {
      if (timer.current) clearTimeout(timer.current);
    },
    [],
  );
  const { tier } = useGlass();
  return (
    <ToastContext.Provider value={show}>
      {children}
      {tier !== 'S' ? (
        <GlassToast message={message} tone="primary" />
      ) : message ? (
        <View style={s.toast} accessibilityLiveRegion="polite" accessibilityRole="alert" pointerEvents="none">
          <Txt variant="body" color={light.surface}>
            {message}
          </Txt>
        </View>
      ) : null}
    </ToastContext.Provider>
  );
}

export const useToast = () => useContext(ToastContext);

const s = StyleSheet.create({
  secondary: {
    minHeight: MIN_TOUCH,
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
    flexDirection: 'row',
    gap: space.xs,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.xl,
  },
  pressed: { opacity: 0.85 },
  pill: { alignSelf: 'flex-start', borderRadius: radii.pill, paddingHorizontal: space.sm + 2, paddingVertical: 3 },
  chipsRow: { flexGrow: 0, flexShrink: 0 },
  chips: { gap: space.sm, paddingVertical: space.sm, alignItems: 'center' },
  chipsWrap: { flexDirection: 'row', flexWrap: 'wrap' },
  chipHit: { minHeight: MIN_TOUCH, marginVertical: -CHIP_BAND, justifyContent: 'center' },
  chip: {
    minHeight: CHIP_HEIGHT,
    justifyContent: 'center',
    borderRadius: radii.pill,
    borderWidth: 1,
    borderColor: light.line,
    paddingHorizontal: space.md + 2,
    backgroundColor: light.surface,
  },
  chipOn: { backgroundColor: light.primaryTint, borderColor: light.primaryTint },
  info: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: space.md, minHeight: 32 },
  // The label keeps its words whole (up to half the row); a long value takes the rest and ends in an ellipsis.
  infoLabel: { flexShrink: 0, maxWidth: '50%' },
  infoValue: { flexShrink: 1, textAlign: 'right' },
  payCard: {
    borderWidth: 1.5,
    borderColor: light.brand,
    borderRadius: radii.tile,
    backgroundColor: light.surface,
    padding: space.lg,
    gap: space.sm,
  },
  scrim: { flex: 1, backgroundColor: 'rgba(23,35,44,0.4)' },
  sheet: {
    backgroundColor: light.surface,
    borderTopLeftRadius: radii.sheet,
    borderTopRightRadius: radii.sheet,
    paddingHorizontal: space.gutter,
    paddingBottom: space.xxl,
    maxHeight: '85%',
  },
  sheetHead: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', minHeight: 56 },
  dialogScrim: { flex: 1, backgroundColor: 'rgba(23,35,44,0.4)', justifyContent: 'center', padding: space.xxl },
  dialog: {
    alignSelf: 'center',
    width: '100%',
    maxWidth: 520,
    backgroundColor: light.surface,
    borderRadius: radii.card,
    padding: space.xxl,
    gap: space.md,
  },
  dialogActions: { flexDirection: 'row', alignItems: 'center', gap: space.md, marginTop: space.sm },
  grow: { flex: 1 },
  pageHeader: { flexDirection: 'row', alignItems: 'center', gap: space.lg, paddingVertical: space.lg },
  center: { alignItems: 'center', justifyContent: 'center', gap: space.lg, padding: space.xxl },
  centerText: { textAlign: 'center' },
  fill: { flex: 1 },
  cluster: { width: 176, height: 120 },
  clusterSide: { position: 'absolute', top: 26 },
  clusterFront: { position: 'absolute', left: 50, top: 0 },
  dataRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.lg,
    minHeight: 52,
    paddingHorizontal: space.lg,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: light.line,
  },
  dataRowOn: { backgroundColor: light.primaryTint },
  toast: {
    position: 'absolute',
    left: space.gutter,
    right: space.gutter,
    bottom: space.huge,
    borderRadius: radii.input,
    backgroundColor: light.ink,
    padding: space.lg,
  },
});

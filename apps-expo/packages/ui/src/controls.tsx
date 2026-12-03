import { useState, type ReactNode } from 'react';
import { ActivityIndicator, Platform, Pressable, StyleSheet, TextInput, View, type TextInputProps } from 'react-native';

import { useFill } from './fill';
import { textFont, Txt } from './text';
import { light, MIN_TOUCH, radii, space } from './tokens';

/** Pay button height: larger than PrimaryButton (52). */
const PAY_HEIGHT = 56;

/** The one filled button of a screen: bright fill, bold label in a colour that reads on it. */
export function PrimaryButton({
  label,
  onPress,
  disabled = false,
  busy = false,
  danger = false,
  compact = false,
}: {
  label: string;
  onPress: () => void;
  disabled?: boolean;
  busy?: boolean;
  /** Refunds, deletes: the danger red with a white label. */
  danger?: boolean;
  /** Console action: as tall and round as SecondaryButton, only as wide as its label. */
  compact?: boolean;
}) {
  const off = disabled || busy;
  const brandFill = useFill();
  const { fill, label: fillLabel } = danger ? { fill: light.danger, label: light.surface } : brandFill;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: off, busy }}
      disabled={off}
      onPress={onPress}
      style={({ pressed }) => [
        s.primary,
        compact ? s.primaryCompact : null,
        { backgroundColor: fill },
        off ? s.primaryOff : null,
        pressed ? s.pressed : null,
      ]}
    >
      {busy ? (
        <ActivityIndicator color={fillLabel} />
      ) : (
        <Txt variant={compact ? 'label' : 'titleSmall'} weight="700" color={off ? light.inkFaint : fillLabel}>
          {label}
        </Txt>
      )}
    </Pressable>
  );
}

/**
 * The pay button of a checkout (Toss merchant review): full width, at least 56 tall, the brand blue with a white
 * bold label (WCAG AA, whatever the owner's fill), and the line above it that no charge follows the payment. Sits in a
 * screen's fixed footer so it stays on screen while the body scrolls.
 */
export function PayButton({
  label,
  note,
  onPress,
  busy = false,
}: {
  label: string;
  note: string;
  onPress: () => void;
  busy?: boolean;
}) {
  return (
    <View style={s.pay}>
      <Txt variant="body" weight="700" style={s.payNote}>
        {note}
      </Txt>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={label}
        accessibilityState={{ disabled: busy, busy }}
        disabled={busy}
        onPress={onPress}
        style={({ pressed }) => [s.payButton, pressed ? s.payPressed : null]}
      >
        {busy ? (
          <ActivityIndicator color={light.surface} />
        ) : (
          <Txt variant="titleSmall" weight="700" color={light.surface} style={s.payLabel}>
            {label}
          </Txt>
        )}
      </Pressable>
    </View>
  );
}

/** Quiet text button (cancel, resend, links). */
export function TextButton({
  label,
  onPress,
  disabled = false,
  color = light.brand,
}: {
  label: string;
  onPress: () => void;
  disabled?: boolean;
  color?: string;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      hitSlop={8}
      style={s.textButton}
    >
      <Txt variant="label" color={disabled ? light.inkMuted : color}>
        {label}
      </Txt>
    </Pressable>
  );
}

/**
 * Row of a list: optional icon, bold first line, muted second line, chevron when it opens something. `inset` is the
 * side padding: the page gutter (default) for a full-width list, 0 inside a padded card.
 */
export function ListRow({
  title,
  subtitle,
  leading,
  trailing,
  onPress,
  selected = false,
  inset = space.gutter,
}: {
  title: string;
  subtitle?: string;
  leading?: ReactNode;
  trailing?: ReactNode;
  onPress?: () => void;
  selected?: boolean;
  inset?: number;
}) {
  return (
    <Pressable
      accessibilityRole={onPress ? 'button' : undefined}
      accessibilityState={onPress ? { selected } : undefined}
      onPress={onPress}
      disabled={!onPress}
      // Inside a padded card (inset 0) the card's gap already spaces the rows: no extra padding above and below.
      style={({ pressed }) => [
        s.row,
        { paddingHorizontal: inset },
        inset === 0 ? s.rowInCard : null,
        selected ? s.rowOn : pressed ? s.rowPressed : null,
      ]}
    >
      {leading}
      <View style={s.rowText}>
        <Txt variant="body">{title}</Txt>
        {subtitle ? (
          <Txt variant="small" color={light.inkMuted}>
            {subtitle}
          </Txt>
        ) : null}
      </View>
      {trailing ?? (onPress ? <Chevron /> : null)}
    </Pressable>
  );
}

export const Chevron = () => (
  <Txt variant="title" color={light.inkMuted} accessible={false}>
    ›
  </Txt>
);

/** Filled input on the light grey surface; on focus a thin ring in the fill colour (web drops its black outline). */
export function Field(props: TextInputProps) {
  const [focused, setFocused] = useState(false);
  const { fill } = useFill();
  return (
    <TextInput
      placeholderTextColor={light.inkMuted}
      maxFontSizeMultiplier={2}
      {...props}
      onFocus={(e) => {
        setFocused(true);
        props.onFocus?.(e);
      }}
      onBlur={(e) => {
        setFocused(false);
        props.onBlur?.(e);
      }}
      style={[
        s.field,
        textFont(),
        props.multiline ? s.fieldMulti : null,
        Platform.OS === 'web' ? s.fieldWeb : null,
        focused ? { borderColor: fill } : null,
        props.style,
      ]}
    />
  );
}

/** Checkbox row with a trailing 필수 / 선택 tag. Screen readers hear the tag with the label, and the note as a hint. */
export function CheckRow({
  label,
  note,
  tag,
  checked,
  onChange,
}: {
  label: string;
  note?: string;
  tag?: string;
  checked: boolean;
  onChange: (next: boolean) => void;
}) {
  const { fill, label: fillLabel } = useFill();
  return (
    <Pressable
      accessibilityRole="checkbox"
      accessibilityState={{ checked }}
      accessibilityLabel={tag ? `${label}, ${tag}` : label}
      accessibilityHint={note}
      onPress={() => onChange(!checked)}
      style={s.check}
    >
      <View style={[s.box, checked ? { backgroundColor: fill, borderColor: fill } : null]}>
        {checked ? (
          <Txt variant="label" weight="800" color={fillLabel} style={s.tick}>
            ✓
          </Txt>
        ) : null}
      </View>
      <View style={s.rowText}>
        <Txt variant="body">{label}</Txt>
        {note ? (
          <Txt variant="small" color={light.inkSoft}>
            {note}
          </Txt>
        ) : null}
      </View>
      {tag ? (
        <Txt variant="small" color={light.inkMuted}>
          {tag}
        </Txt>
      ) : null}
    </Pressable>
  );
}

export const Hairline = () => <View style={s.hairline} />;

const s = StyleSheet.create({
  primary: {
    minHeight: 52,
    borderRadius: radii.input,
    backgroundColor: light.fill,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.xl,
  },
  primaryCompact: { minHeight: MIN_TOUCH, borderRadius: radii.pill, alignSelf: 'flex-start' },
  primaryOff: { backgroundColor: light.surfaceHigh },
  pay: { gap: space.sm },
  payNote: { textAlign: 'center' },
  payButton: {
    minHeight: PAY_HEIGHT,
    borderRadius: radii.input,
    backgroundColor: light.brand,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: space.xl,
  },
  payLabel: { fontSize: 18, textAlign: 'center' },
  payPressed: { backgroundColor: light.brandDeep },
  pressed: { opacity: 0.85 },
  textButton: { minHeight: MIN_TOUCH, justifyContent: 'center', paddingHorizontal: space.sm },
  row: {
    minHeight: 56,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingHorizontal: space.gutter,
    paddingVertical: space.md,
  },
  rowInCard: { paddingVertical: 0 },
  rowOn: { backgroundColor: light.primaryTint },
  rowPressed: { backgroundColor: light.surfaceHigh },
  rowText: { flex: 1, gap: 2 },
  field: {
    minHeight: 56,
    borderRadius: radii.input,
    backgroundColor: light.surfaceHigh,
    paddingHorizontal: space.lg,
    fontSize: 16,
    color: light.ink,
    borderWidth: 1.5,
    borderColor: 'transparent',
  },
  // The first line sits where a single-line field's text sits (about 16 px down a 56 px box).
  fieldMulti: { paddingVertical: space.lg, textAlignVertical: 'top' },
  fieldWeb: { outlineStyle: 'none' } as object,
  check: { flexDirection: 'row', alignItems: 'center', gap: space.md, minHeight: MIN_TOUCH, paddingVertical: space.sm },
  box: {
    width: 22,
    height: 22,
    borderRadius: 6,
    borderWidth: 1.5,
    borderColor: light.inkSoft,
    alignItems: 'center',
    justifyContent: 'center',
  },
  tick: { fontSize: 14 },
  hairline: { height: StyleSheet.hairlineWidth, backgroundColor: light.line },
});

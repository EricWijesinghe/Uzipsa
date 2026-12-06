import { useState, type ReactNode } from 'react';
import { ActivityIndicator, Platform, Pressable, StyleSheet, TextInput, View, type TextInputProps } from 'react-native';

import { useFill } from './fill';
import { GlassPill } from './glass/pill';
import { useGlass } from './glass/state';
import { textFont, Txt } from './text';
import { light, MIN_TOUCH, radii, space } from './tokens';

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
  const { tier } = useGlass();
  const { fill, label: fillLabel } = danger ? { fill: light.danger, label: light.surface } : brandFill;
  // Inside a glass provider (console, team, customer_glass) the button is liquid glass; outside it, as before.
  if (tier !== 'S') {
    const tone = danger ? 'danger' : 'primary';
    return <GlassPill fit={compact} {...{ label, onPress, disabled, busy, compact, tone }} />;
  }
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
      <View style={s.rowTrail}>{trailing ?? (onPress ? <Chevron /> : null)}</View>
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
  // The title keeps at least half the row: a long trailing value is capped (and cut with an ellipsis by the caller's
  // numberOfLines) instead of squeezing the title to one letter per line. A long title wraps between words.
  rowText: { flex: 1, minWidth: '40%', gap: 2 },
  rowTrail: { flexShrink: 1, maxWidth: '50%', flexDirection: 'row', alignItems: 'center', justifyContent: 'flex-end' },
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

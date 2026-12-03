// Rows the v1.9 design draws on the browse screens (c02, c06–c07): radio rows, numbered steps and check lists.
// shortcut: kept in the customer app until a second app needs them, then they move to @uzipsa/ui.
import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { Pressable, StyleSheet, View } from 'react-native';

import { Txt, light, space, useFill } from '@uzipsa/ui';

const RADIO = 22;

/** A thin-lined row with the choice on the left and a round radio on the right (c07b, c07m1). */
export function RadioRow({
  title,
  subtitle,
  selected,
  onPress,
}: {
  title: string;
  subtitle?: string;
  selected: boolean;
  onPress: () => void;
}) {
  const { fill } = useFill();
  return (
    <Pressable
      accessibilityRole="radio"
      accessibilityState={{ checked: selected }}
      accessibilityLabel={subtitle ? `${title}, ${subtitle}` : title}
      onPress={onPress}
      style={[s.radioRow, subtitle ? s.radioRowTwo : null]}
    >
      <View style={s.grow}>
        <Txt>{title}</Txt>
        {subtitle ? (
          <Txt variant="small" color={light.inkMuted}>
            {subtitle}
          </Txt>
        ) : null}
      </View>
      <View style={[s.radio, selected ? { borderWidth: 7, borderColor: fill } : null]} />
    </Pressable>
  );
}

/** Numbered steps: the number in the brand colour, a bold line and a small soft line under it (c02, c07m). */
export function NumberedSteps({ steps }: { steps: readonly { title: string; body: string }[] }) {
  return (
    <>
      {steps.map((st, i) => (
        <View key={st.title} style={s.step}>
          <Txt weight="800" color={light.brand} style={s.num}>
            {String(i + 1)}
          </Txt>
          <View style={s.grow}>
            <Txt weight="700">{st.title}</Txt>
            <Txt variant="small" color={light.inkSoft}>
              {st.body}
            </Txt>
          </View>
        </View>
      ))}
    </>
  );
}

/** "이런 걸 해요": a check mark in the brand colour before each line (c07). */
export function CheckList({ items }: { items: readonly string[] }) {
  return (
    <>
      {items.map((item) => (
        <View key={item} style={s.check}>
          <MaterialIcons name="check" size={20} color={light.brand} style={s.checkMark} />
          <Txt style={s.grow}>{item}</Txt>
        </View>
      ))}
    </>
  );
}

/** "알아 두세요": small soft lines, each with a leading dot. */
export function NoteLines({ title, lines }: { title: string; lines: readonly string[] }) {
  if (lines.length === 0) return null;
  return (
    <View style={s.notes}>
      <Txt variant="titleSmall" weight="700" style={s.notesTitle} accessibilityRole="header">
        {title}
      </Txt>
      {lines.map((n) => (
        <Txt key={n} variant="small" color={light.inkSoft}>
          {`· ${n}`}
        </Txt>
      ))}
    </View>
  );
}

const s = StyleSheet.create({
  grow: { flex: 1 },
  radioRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.md,
    paddingVertical: 14,
    minHeight: 44,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  radioRowTwo: { paddingVertical: space.md },
  radio: { width: RADIO, height: RADIO, borderRadius: RADIO / 2, borderWidth: 1.5, borderColor: light.inkFaint },
  step: { flexDirection: 'row', alignItems: 'flex-start', gap: space.md },
  num: { width: 20 },
  check: { flexDirection: 'row', alignItems: 'flex-start', gap: space.sm },
  checkMark: { marginTop: 1 },
  notes: { gap: space.xs },
  notesTitle: { marginBottom: space.xs },
});

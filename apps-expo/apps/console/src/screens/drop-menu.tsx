// A list that opens right under its button (design v1.9 k05a, and the hour field of k04): white, a thin line and one
// shallow shadow (lower than a dialog's); the picked row light blue with a check. A tap outside closes it.
// shortcut: lives with the screens that use it; move it to @uzipsa/ui when a second app needs one.

import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { useEffect, useState, type RefObject } from 'react';
import { Modal, Pressable, ScrollView, StyleSheet, View } from 'react-native';

import { MIN_TOUCH, Txt, light, radii, space } from '@uzipsa/ui';

const OPTION = 36;
const GAP = 4;
/** Taller lists scroll inside the menu. */
const MAX_HEIGHT = 432;

interface Box {
  x: number;
  y: number;
  w: number;
  h: number;
}

export interface Measurable {
  measureInWindow: (cb: (x: number, y: number, w: number, h: number) => void) => void;
}

export function DropMenu<K extends string>({
  visible,
  anchor,
  options,
  value,
  onPick,
  onClose,
  closeLabel,
  width,
  align = 'left',
}: {
  visible: boolean;
  anchor: RefObject<Measurable | null>;
  options: readonly { key: K; label: string }[];
  value: K;
  onPick: (key: K) => void;
  onClose: () => void;
  closeLabel: string;
  /** The button's own width when left out. */
  width?: number;
  /** Which edge of the button the list lines up with. */
  align?: 'left' | 'right';
}) {
  const [box, setBox] = useState<Box | null>(null);
  useEffect(() => {
    if (visible) anchor.current?.measureInWindow((x, y, w, h) => setBox({ x, y, w, h }));
  }, [visible, anchor]);
  const at = box ?? { x: 0, y: 0, w: width ?? 0, h: 0 };
  const w = width ?? at.w;
  const place = { top: at.y + at.h + GAP, left: align === 'right' ? at.x + at.w - w : at.x, width: w };
  return (
    <Modal visible={visible} transparent animationType="none" onRequestClose={onClose}>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={closeLabel}
        style={StyleSheet.absoluteFill}
        onPress={onClose}
      />
      <View style={[s.menu, place]}>
        <ScrollView style={s.scroll}>
          {options.map((o) => {
            const on = o.key === value;
            return (
              <Pressable
                key={o.key}
                accessibilityRole="button"
                accessibilityState={{ selected: on }}
                hitSlop={{ top: (MIN_TOUCH - OPTION) / 2, bottom: (MIN_TOUCH - OPTION) / 2 }}
                onPress={() => onPick(o.key)}
                style={({ hovered }) => [s.option, on ? s.on : hovered ? s.hover : null]}
              >
                <Txt weight={on ? '700' : '400'} style={s.label} numberOfLines={1}>
                  {o.label}
                </Txt>
                {on ? <MaterialIcons name="check" size={18} color={light.brand} /> : null}
              </Pressable>
            );
          })}
        </ScrollView>
      </View>
    </Modal>
  );
}

const s = StyleSheet.create({
  menu: {
    position: 'absolute',
    padding: 6,
    borderWidth: 1,
    borderColor: light.line,
    borderRadius: radii.chip,
    backgroundColor: light.surface,
    boxShadow: '0 8px 24px rgba(23,35,44,0.12)',
  },
  scroll: { maxHeight: MAX_HEIGHT },
  option: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: space.sm,
    minHeight: OPTION,
    paddingHorizontal: 10,
    borderRadius: 8,
  },
  on: { backgroundColor: light.primaryTint },
  hover: { backgroundColor: light.surfaceHigh },
  label: { flex: 1, fontSize: 14 },
});

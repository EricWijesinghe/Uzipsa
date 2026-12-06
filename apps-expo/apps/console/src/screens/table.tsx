// Console table pieces of design v1.9 (console.html .tabs/.tbl/.radio): underline tabs, a hairline table with a grey
// header row, a small sale/visible switch for a table cell, and a radio row. Used by 서비스 가격, 배너, 고객, 재무,
// 쿠폰 · 콘텐츠 and 견적 데스크; not in the foundation's components yet, so they live beside those screens.

import type { ReactNode } from 'react';
import { Pressable, ScrollView, StyleSheet, Switch, View, useWindowDimensions, type ViewStyle } from 'react-native';

import { Txt, light, space, useFill } from '@uzipsa/ui';
import { GlassTabs, useGlass, useGlassLook } from '@uzipsa/ui/src/glass';

import { WIDE } from '../kit';

/** Underline tabs (design: tabs, not chips, so they never read as a filter). */
export function Tabs<K extends string>({
  tabs,
  value,
  onChange,
}: {
  tabs: readonly { key: K; label: string }[];
  value: K;
  onChange: (key: K) => void;
}) {
  const { tier } = useGlass();
  // While the console shows glass: the chosen tab's glass slides under the labels.
  if (tier !== 'S') return <GlassTabs tabs={tabs} value={value} onChange={onChange} />;
  return (
    <View style={s.tabs} accessibilityRole="tablist">
      {tabs.map((tb) => {
        const on = tb.key === value;
        return (
          <Pressable
            key={tb.key}
            accessibilityRole="tab"
            accessibilityState={{ selected: on }}
            onPress={() => onChange(tb.key)}
            style={[s.tab, on ? s.tabOn : null]}
          >
            <Txt variant="body" weight={on ? '700' : '600'} color={on ? light.ink : light.inkMuted}>
              {tb.label}
            </Txt>
          </Pressable>
        );
      })}
    </View>
  );
}

/** Narrowest a table is drawn: a phone scrolls it sideways instead of wrapping each cell one word per line. */
export const TABLE_MIN = 640;

/** Hairline-ruled table on glass (the surface colour without glass); scrolls sideways when the screen is narrower. */
export function Table({ children, style }: { children: ReactNode; style?: ViewStyle }) {
  const { width } = useWindowDimensions();
  const look = useGlassLook();
  const body = <View style={[s.table, look.card, s.square, style]}>{children}</View>;
  if (width >= WIDE) return body;
  return (
    <ScrollView horizontal showsHorizontalScrollIndicator contentContainerStyle={s.scroll}>
      {body}
    </ScrollView>
  );
}

/** One row: 52 high (40 and grey for the header), cells side by side 16 apart; `faded` for switched-off rows. */
export function Tr({
  head = false,
  faded = false,
  onPress,
  label,
  children,
}: {
  head?: boolean;
  faded?: boolean;
  onPress?: () => void;
  label?: string;
  children: ReactNode;
}) {
  const style = [s.tr, head ? s.trHead : null, faded ? s.faded : null];
  if (!onPress) return <View style={style}>{children}</View>;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      onPress={onPress}
      style={({ pressed }) => [...style, pressed ? s.pressed : null]}
    >
      {children}
    </Pressable>
  );
}

/** A cell `flex` parts wide (or a fixed `width`); text children get the row's type, header cells the small grey one. */
export function Td({
  flex = 1,
  width,
  end = false,
  head = false,
  muted = false,
  strong = false,
  children,
}: {
  flex?: number;
  width?: number;
  end?: boolean;
  head?: boolean;
  muted?: boolean;
  strong?: boolean;
  children?: ReactNode;
}) {
  const box: ViewStyle[] = [width === undefined ? { flex, minWidth: 0 } : { width }, end ? s.end : s.start];
  const text = typeof children === 'string' || typeof children === 'number';
  return (
    <View style={box}>
      {text ? (
        <Txt
          variant={head ? 'small' : 'body'}
          weight={strong ? '700' : undefined}
          color={head || muted ? light.inkMuted : light.ink}
          style={head ? s.headText : s.cellText}
        >
          {String(children)}
        </Txt>
      ) : (
        children
      )}
    </View>
  );
}

/** The 판매/보임 switch in a table cell, drawn at 80 % like the design. */
export function CellSwitch({
  value,
  label,
  onChange,
}: {
  value: boolean;
  label: string;
  onChange: (v: boolean) => void;
}) {
  const { fill } = useFill();
  return (
    <Switch
      accessibilityLabel={label}
      value={value}
      onValueChange={onChange}
      trackColor={{ true: fill, false: light.switchOff }}
      thumbColor={light.surface}
      style={s.switch}
      {...{ activeThumbColor: light.surface }}
    />
  );
}

/** One choice of a radio group: ring, label and an optional grey hint under it. */
export function RadioRow({
  label,
  hint,
  on,
  disabled = false,
  onPress,
}: {
  label: string;
  hint?: string;
  on: boolean;
  disabled?: boolean;
  onPress: () => void;
}) {
  const { fill } = useFill();
  return (
    <Pressable
      accessibilityRole="radio"
      accessibilityState={{ checked: on, disabled }}
      accessibilityLabel={label}
      disabled={disabled}
      onPress={onPress}
      style={[s.radioRow, disabled ? s.faded : null]}
    >
      <View style={[s.radio, on ? { borderColor: fill } : null]}>
        {on ? <View style={[s.dot, { backgroundColor: fill }]} /> : null}
      </View>
      <View style={s.grow}>
        <Txt>{label}</Txt>
        {hint ? (
          <Txt variant="small" color={light.inkMuted}>
            {hint}
          </Txt>
        ) : null}
      </View>
    </Pressable>
  );
}

/** Title and grey hint on the left, a control on the right, a hairline under (k08d, k08e, x04 rows). */
export function SettingRow({ title, hint, children }: { title: string; hint?: string; children: ReactNode }) {
  return (
    <View style={s.setting}>
      <View style={s.grow}>
        <Txt weight="700">{title}</Txt>
        {hint ? (
          <Txt variant="small" color={light.inkMuted}>
            {hint}
          </Txt>
        ) : null}
      </View>
      {children}
    </View>
  );
}

const RADIO = 20;

const s = StyleSheet.create({
  grow: { flex: 1, minWidth: 0 },
  tabs: { flexDirection: 'row', gap: space.xxl, borderBottomWidth: 1, borderBottomColor: light.line, flexWrap: 'wrap' },
  tab: { paddingVertical: space.md, borderBottomWidth: 2, borderBottomColor: 'transparent', marginBottom: -1 },
  tabOn: { borderBottomColor: light.ink },
  table: { borderTopWidth: 1, borderTopColor: light.line, backgroundColor: light.surface },
  // The glass card look without its round corners (rows run to the edges) and shadow-free on a phone's scroller.
  square: { borderRadius: 0 },
  scroll: { minWidth: TABLE_MIN, flexGrow: 1 },
  tr: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.lg,
    minHeight: 52,
    paddingHorizontal: space.lg,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
  trHead: { minHeight: 40, backgroundColor: light.canvas },
  faded: { opacity: 0.55 },
  pressed: { backgroundColor: light.surfaceHigh },
  start: { alignItems: 'flex-start', justifyContent: 'center' },
  end: { alignItems: 'flex-end', justifyContent: 'center' },
  headText: { fontSize: 12 },
  cellText: { fontSize: 14, lineHeight: 20 },
  switch: { transform: [{ scale: 0.8 }] },
  radioRow: { flexDirection: 'row', alignItems: 'center', gap: space.md, paddingVertical: space.sm, minHeight: 44 },
  radio: {
    width: RADIO,
    height: RADIO,
    borderRadius: RADIO / 2,
    borderWidth: 2,
    borderColor: light.switchOff,
    alignItems: 'center',
    justifyContent: 'center',
  },
  dot: { width: RADIO / 2, height: RADIO / 2, borderRadius: RADIO / 4 },
  setting: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.lg,
    paddingVertical: space.lg,
    borderBottomWidth: 1,
    borderBottomColor: light.line,
  },
});

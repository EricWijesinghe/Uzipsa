// The flowing tab bar (owner, m36): a pill glides to the chosen tab with a liquid stretch, the icons crossfade from
// outline to filled. On glass the bar floats as `bar` glass over the cool backdrop; on tier S it is the flat bar of
// the design guide, the pill a faint tint. Structural props, so expo-router's `tabBar` passes its own straight in.
import { useEffect, useState, type ReactNode } from 'react';
import {
  Animated,
  Easing,
  Platform,
  Pressable,
  StyleSheet,
  View,
  type ColorValue,
  type LayoutChangeEvent,
} from 'react-native';

import { useFill } from '../fill';
import { Txt } from '../text';
import { light, radii, space } from '../tokens';
import { alpha, surfaceLight } from './liquid';
import { duration, springs } from './motion';
import { useGlass } from './state';
import { GlassSurface } from './surface';
import { pageBackdrop } from './tokens';

const NATIVE = Platform.OS !== 'web';

type Options = {
  title?: string;
  tabBarIcon?: (p: { focused: boolean; color: ColorValue; size: number }) => ReactNode;
  tabBarBadge?: number | string;
  tabBarAccessibilityLabel?: string;
};
export type FlowTabBarProps = {
  state: { index: number; routes: readonly { key: string; name: string }[] };
  descriptors: Record<string, { options: Options }>;
  emitter: {
    emit: (e: { type: 'tabPress'; target: string; canPreventDefault: true }) => { defaultPrevented: boolean };
  };
  navigateToTab: (routeKey: string) => void;
  insets: { bottom: number };
};

/** How far the pill stretches while it travels (scaleX), the liquid in-between. */
export const STRETCH = 1.28;
const ICON = 26;
const BAR_H = 56;
const PILL_INSET = 6;

/** The pill's travel: it slides to `x` and stretches out and back on the way; a new tap mid-way retargets. */
function usePill(x: number, reduced: boolean) {
  const [pos] = useState(() => new Animated.Value(x));
  const [stretch] = useState(() => new Animated.Value(1));
  useEffect(() => {
    if (reduced) {
      pos.setValue(x);
      return undefined;
    }
    const run = Animated.parallel([
      Animated.spring(pos, { toValue: x, useNativeDriver: NATIVE, ...springs.bouncy }),
      Animated.sequence([
        Animated.timing(stretch, {
          toValue: STRETCH,
          duration: duration.micro,
          easing: Easing.out(Easing.quad),
          useNativeDriver: NATIVE,
        }),
        Animated.spring(stretch, { toValue: 1, useNativeDriver: NATIVE, ...springs.gentle }),
      ]),
    ]);
    run.start();
    return () => run.stop();
  }, [x, reduced, pos, stretch]);
  return { pos, stretch };
}

function TabIcon({ render, focused, reduced }: { render: Options['tabBarIcon']; focused: boolean; reduced: boolean }) {
  const [on] = useState(() => new Animated.Value(focused ? 1 : 0));
  useEffect(() => {
    const run = Animated.timing(on, {
      toValue: focused ? 1 : 0,
      duration: reduced ? duration.reduced : duration.short,
      useNativeDriver: NATIVE,
    });
    run.start();
    return () => run.stop();
  }, [focused, reduced, on]);
  if (!render) return null;
  const off = on.interpolate({ inputRange: [0, 1], outputRange: [1, 0] });
  const lift = reduced ? 1 : on.interpolate({ inputRange: [0, 1], outputRange: [1, 1.08] });
  return (
    <View style={s.icon}>
      <Animated.View style={[s.layer, { opacity: off }]}>
        {render({ focused: false, color: light.inkMuted, size: ICON })}
      </Animated.View>
      <Animated.View style={[s.layer, { opacity: on, transform: [{ scale: lift }] }]}>
        {render({ focused: true, color: light.ink, size: ICON })}
      </Animated.View>
    </View>
  );
}

export function FlowTabBar({ state, descriptors, emitter, navigateToTab, insets }: FlowTabBarProps) {
  const { tier, reduceMotion } = useGlass();
  const { fill } = useFill();
  const [width, setWidth] = useState(0);
  const step = state.routes.length ? width / state.routes.length : 0;
  const { pos, stretch } = usePill(state.index * step, reduceMotion);
  const glass = tier !== 'S';
  const lit = tier === 'G2' || tier === 'W' || tier === 'G3';
  const row = (
    <View style={s.row} onLayout={(e: LayoutChangeEvent) => setWidth(e.nativeEvent.layout.width)}>
      {step > 0 ? (
        <Animated.View
          pointerEvents="none"
          style={[
            s.pill,
            { width: step - PILL_INSET * 2, transform: [{ translateX: pos }, { scaleX: stretch }] },
            glass
              ? { backgroundColor: 'rgba(255,255,255,0.72)', boxShadow: lit ? surfaceLight.inner : undefined }
              : { backgroundColor: alpha(fill, 0.08) },
          ]}
        />
      ) : null}
      {state.routes.map((route, i) => {
        const { options } = descriptors[route.key] ?? { options: {} };
        const focused = state.index === i;
        const label = options.title ?? route.name;
        const press = () => {
          const e = emitter.emit({ type: 'tabPress', target: route.key, canPreventDefault: true });
          if (!focused && !e.defaultPrevented) navigateToTab(route.key);
        };
        return (
          <Pressable
            key={route.key}
            accessibilityRole="button"
            accessibilityState={{ selected: focused }}
            accessibilityLabel={options.tabBarAccessibilityLabel ?? label}
            onPress={press}
            style={s.tab}
          >
            <TabIcon render={options.tabBarIcon} focused={focused} reduced={reduceMotion} />
            <Txt variant="label" weight="600" color={focused ? light.ink : light.inkMuted}>
              {label}
            </Txt>
            {options.tabBarBadge !== undefined ? (
              <View style={[s.badge, { backgroundColor: light.danger }]}>
                <Txt variant="label" weight="700" color="#FFFFFF">
                  {String(options.tabBarBadge)}
                </Txt>
              </View>
            ) : null}
          </Pressable>
        );
      })}
    </View>
  );
  if (!glass) return <View style={[s.flat, { paddingBottom: insets.bottom }]}>{row}</View>;
  return (
    <View style={[pageBackdrop(tier), s.dock, { paddingBottom: insets.bottom + space.sm }]}>
      <GlassSurface material="bar" elevation="e2" style={s.floating}>
        {row}
      </GlassSurface>
    </View>
  );
}

const BADGE = 18;

const s = StyleSheet.create({
  flat: { backgroundColor: light.surface, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: light.line },
  dock: { paddingHorizontal: space.md, paddingTop: space.xs },
  floating: { borderRadius: radii.sheet, borderCurve: 'continuous', overflow: 'hidden' },
  row: { flexDirection: 'row', height: BAR_H },
  pill: {
    position: 'absolute',
    top: PILL_INSET,
    bottom: PILL_INSET,
    left: PILL_INSET,
    borderRadius: radii.pill,
  },
  tab: { flex: 1, alignItems: 'center', justifyContent: 'center', gap: 2 },
  icon: { width: ICON, height: ICON },
  layer: { position: 'absolute', top: 0, right: 0, bottom: 0, left: 0, alignItems: 'center', justifyContent: 'center' },
  badge: {
    position: 'absolute',
    top: 4,
    left: '55%',
    minWidth: BADGE,
    height: BADGE,
    borderRadius: BADGE / 2,
    paddingHorizontal: 4,
    alignItems: 'center',
    justifyContent: 'center',
  },
});

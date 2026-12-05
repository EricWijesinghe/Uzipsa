// The glass state every glass piece reads, with no native glass import: the shared buttons, the liquid controls and
// the customer app (which has no expo-glass-effect) use this file; provider.tsx adds Liquid Glass on top.
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ComponentType,
  type ReactNode,
} from 'react';
import { Platform, type StyleProp, type ViewStyle } from 'react-native';

import { backdropSupported, loadSolid, NO_A11Y, saveSolid, watchA11y, type A11y } from './probe';
import { pickTier, type GlassTier, type TierInput } from './tier';

/** The native Liquid Glass view (tier G1 only), handed in by GlassProvider. */
export type NativeGlass = ComponentType<{
  glassEffectStyle: 'regular' | 'clear';
  tintColor: string;
  colorScheme: 'light';
  style?: StyleProp<ViewStyle>;
  children?: ReactNode;
}>;

export type GlassState = {
  tier: GlassTier;
  reduceMotion: boolean;
  highContrast: boolean;
  /** The in-app "투명 효과 끄기" switch. */
  solid: boolean;
  setSolid: (on: boolean) => void;
  native?: NativeGlass;
};

// Outside a provider everything is solid: an app that never opted in keeps opaque surfaces.
const GlassContext = createContext<GlassState>({
  tier: 'S',
  reduceMotion: false,
  highContrast: false,
  solid: false,
  setSolid: () => undefined,
});

/** Glass over glass is banned: a piece inside another surface draws no blur of its own. */
export const Nested = createContext(false);

export type DeviceInput = Omit<TierInput, keyof A11y | 'forceSolid'>;

/**
 * The device half of the tier input, without Liquid Glass (GlassProvider adds it).
 * shortcut: expo-device and expo-battery are not installed yet (they ride the spec's R2 native release), so memory,
 * year class and low power read as unknown; Android lite tiering uses the API level only until then.
 */
export function baseDevice(): DeviceInput {
  return {
    os: Platform.OS,
    liquidGlass: false,
    backdropFilter: Platform.OS === 'web' && backdropSupported(),
    totalMemory: null,
    yearClass: null,
    apiLevel: Platform.OS === 'android' ? Number(Platform.Version) : undefined,
    lowPower: false,
  };
}

/** Probes once, follows the accessibility settings, and owns the persisted solid switch. */
export function GlassStateProvider({
  device,
  forceSolid = false,
  native,
  children,
}: {
  device: () => DeviceInput;
  forceSolid?: boolean;
  native?: NativeGlass;
  children: ReactNode;
}) {
  const [input] = useState(device);
  const [a11y, setA11y] = useState<A11y>(NO_A11Y);
  const [solid, setSolidState] = useState(() => loadSolid());
  useEffect(() => watchA11y(setA11y), []);
  const setSolid = useCallback((on: boolean) => {
    saveSolid(on);
    setSolidState(on);
  }, []);
  const value = useMemo<GlassState>(
    () => ({
      tier: pickTier({ ...input, ...a11y, forceSolid: forceSolid || solid }),
      reduceMotion: a11y.reduceMotion,
      highContrast: a11y.highContrast,
      solid,
      setSolid,
      native,
    }),
    [input, a11y, forceSolid, solid, setSolid, native],
  );
  return <GlassContext.Provider value={value}>{children}</GlassContext.Provider>;
}

/**
 * Glass without Liquid Glass (tint, highlights and web blur only): the customer app behind customer_glass. `on` false
 * is tier S, today's solid look, without remounting the app when the switch arrives.
 */
export function LiteGlassProvider({ on, children }: { on: boolean; children: ReactNode }) {
  return (
    <GlassStateProvider device={baseDevice} forceSolid={!on}>
      {children}
    </GlassStateProvider>
  );
}

export const useGlass = (): GlassState => useContext(GlassContext);

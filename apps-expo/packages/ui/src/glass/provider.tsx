import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';

import { deviceInput, loadSolid, NO_A11Y, saveSolid, watchA11y, type A11y } from './probe';
import { pickTier, type GlassTier } from './tier';

export type GlassState = {
  tier: GlassTier;
  reduceMotion: boolean;
  highContrast: boolean;
  /** The in-app "투명 효과 끄기" switch. */
  solid: boolean;
  setSolid: (on: boolean) => void;
};

// Outside a provider everything is solid: an app that never opted in keeps opaque surfaces.
const GlassContext = createContext<GlassState>({
  tier: 'S',
  reduceMotion: false,
  highContrast: false,
  solid: false,
  setSolid: () => undefined,
});

/** Probes the device once, follows the accessibility settings, and owns the persisted solid switch. */
export function GlassProvider({ forceSolid = false, children }: { forceSolid?: boolean; children: ReactNode }) {
  const [device] = useState(deviceInput);
  const [a11y, setA11y] = useState<A11y>(NO_A11Y);
  const [solid, setSolidState] = useState(() => loadSolid());
  useEffect(() => watchA11y(setA11y), []);
  const setSolid = useCallback((on: boolean) => {
    saveSolid(on);
    setSolidState(on);
  }, []);
  const value = useMemo<GlassState>(
    () => ({
      tier: pickTier({ ...device, ...a11y, forceSolid: forceSolid || solid }),
      reduceMotion: a11y.reduceMotion,
      highContrast: a11y.highContrast,
      solid,
      setSolid,
    }),
    [device, a11y, forceSolid, solid, setSolid],
  );
  return <GlassContext.Provider value={value}>{children}</GlassContext.Provider>;
}

export const useGlass = (): GlassState => useContext(GlassContext);

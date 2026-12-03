import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';

import { secureKeyStore, type KeyStore } from '@uzipsa/api';
import { GlassProvider } from '@uzipsa/ui/src/glass';

let store: KeyStore = secureKeyStore;

/** Secure storage for the install id and settings; tests swap in a memory store. */
export const appStore = () => store;
export const setAppStore = (next: KeyStore) => {
  store = next;
};

/** 'en' when the user picked English; the app opens in Korean otherwise. */
export const LANG_KEY = 'team.lang';

/** '1' when the user switched glass on; solid otherwise (the team default for sunlight, plan §11). */
export const GLASS_KEY = 'team.glass';

type GlassPref = { glass: boolean; setGlass: (on: boolean) => void };
const GlassPrefContext = createContext<GlassPref>({ glass: false, setGlass: () => undefined });

/** The glass kit, solid unless the user turned the glass effect on; the choice is kept on the phone. */
export function GlassPrefProvider({ children }: { children: ReactNode }) {
  const [glass, setState] = useState(false);
  useEffect(() => {
    let live = true;
    appStore()
      .get(GLASS_KEY)
      .then((v) => live && setState(v === '1'))
      .catch(() => undefined); // unreadable storage keeps the solid default
    return () => {
      live = false;
    };
  }, []);
  const setGlass = useCallback((on: boolean) => {
    setState(on);
    appStore()
      .set(GLASS_KEY, on ? '1' : '0')
      .catch(() => undefined); // the switch still applies until the app restarts
  }, []);
  const value = useMemo(() => ({ glass, setGlass }), [glass, setGlass]);
  return (
    <GlassPrefContext.Provider value={value}>
      <GlassProvider forceSolid={!glass}>{children}</GlassProvider>
    </GlassPrefContext.Provider>
  );
}

export const useGlassPref = () => useContext(GlassPrefContext);

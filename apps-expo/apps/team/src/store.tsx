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

/** '0' when the user switched glass off; glass otherwise (owner, m36: liquid glass in every app; the switch stays for sunlight). */
export const GLASS_KEY = 'team.glass';

type GlassPref = { glass: boolean; setGlass: (on: boolean) => void };
const GlassPrefContext = createContext<GlassPref>({ glass: true, setGlass: () => undefined });

/** The glass kit, glass unless the user turned the glass effect off; the choice is kept on the phone. */
export function GlassPrefProvider({ children }: { children: ReactNode }) {
  const [glass, setState] = useState(true);
  useEffect(() => {
    let live = true;
    appStore()
      .get(GLASS_KEY)
      .then((v) => live && setState(v !== '0'))
      .catch(() => undefined); // unreadable storage keeps the glass default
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

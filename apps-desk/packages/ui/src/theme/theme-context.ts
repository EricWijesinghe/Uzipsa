import { createContext, use } from 'react';

import type { ThemePreference } from './theme';

export interface ThemeContextValue {
  readonly preference: ThemePreference;
}

export const ThemeContext = createContext<ThemeContextValue | null>(null);

export function useTheme(): ThemeContextValue {
  const value = use(ThemeContext);
  if (value === null) {
    throw new Error('useTheme 은 UiProvider 안에서만 쓸 수 있다');
  }
  return value;
}

import { ThemeContext } from './theme-context';

import type { ThemeContextValue } from './theme-context';
import type { ReactElement, ReactNode } from 'react';

const LIGHT: ThemeContextValue = { preference: 'light' };

export function ThemeProvider({ children }: { readonly children: ReactNode }): ReactElement {
  return <ThemeContext value={LIGHT}>{children}</ThemeContext>;
}

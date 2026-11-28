import { createContext, useContext, useMemo, type ReactNode } from 'react';

import { light, readableOn } from './tokens';

const HEX = /^#[0-9a-f]{6}$/i;
const FillContext = createContext(light.fill);

/**
 * The owner's fill colour (console 설정, `/brand` `primary_color`) for filled buttons and selected controls. Anything
 * but #RRGGBB keeps the design guide's fill.
 */
export function FillProvider({ fill, children }: { fill?: string | null; children: ReactNode }) {
  const value = fill && HEX.test(fill) ? fill : light.fill;
  return <FillContext.Provider value={value}>{children}</FillContext.Provider>;
}

/** The fill colour in use and the label colour that reads on it. */
export function useFill(): { fill: string; label: string } {
  const fill = useContext(FillContext);
  return useMemo(() => ({ fill, label: readableOn(fill) }), [fill]);
}

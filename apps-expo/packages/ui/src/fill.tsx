import { createContext, useContext, useMemo, type ReactNode } from 'react';

import { light, readableOn } from './tokens';

const HEX = /^#[0-9a-f]{6}$/i;
const FillContext = createContext(light.fill);

/**
 * The fill colour from `/brand`: the owner's 버튼 채움 (`fill_color`) when set, else the 대표색 (`primary_color`) as
 * before the two were split; null when neither is #RRGGBB.
 */
export function ownerFill(brand?: { fill_color?: unknown; primary_color?: unknown } | null): string | null {
  for (const v of [brand?.fill_color, brand?.primary_color]) {
    if (typeof v === 'string' && HEX.test(v.trim())) return v.trim();
  }
  return null;
}

/**
 * The owner's fill colour (console 설정, see {@link ownerFill}) for filled buttons and selected controls. Anything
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

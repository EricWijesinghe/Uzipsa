import type { ReactNode } from 'react';
import { Platform } from 'react-native';

import { glassKit } from './native';
import { baseDevice, GlassStateProvider, type DeviceInput } from './state';

export { useGlass, type GlassState } from './state';

/** The device half of the tier input, with Liquid Glass on iOS 26. */
export function deviceInput(): DeviceInput {
  return { ...baseDevice(), liquidGlass: Platform.OS === 'ios' && !!glassKit()?.isLiquidGlassAvailable() };
}

/** Probes the device once, follows the accessibility settings, and owns the persisted solid switch. */
export function GlassProvider({ forceSolid = false, children }: { forceSolid?: boolean; children: ReactNode }) {
  return (
    <GlassStateProvider device={deviceInput} forceSolid={forceSolid} native={glassKit()?.GlassView}>
      {children}
    </GlassStateProvider>
  );
}

import { useEffect, useState } from 'react';
import { Platform, type ViewStyle } from 'react-native';

import { easing, transition, type Curve } from './motion';

export type Phase = 'entering' | 'shown' | 'exiting';

/**
 * Keeps UI mounted through its exit. It mounts `entering`, turns `shown` two frames later (so the first frame paints
 * the start values and the transition runs from them), turns `exiting` at once when `visible` goes false (hidden from
 * focus and screen readers from then on) and unmounts after `exitMs`. Re-showing mid-exit retargets from where it is.
 * `appear` false: UI visible on the first render is `shown` at once (page chrome is there when the page loads).
 */
export function usePresence(visible: boolean, exitMs: number, appear = true): { mounted: boolean; phase: Phase } {
  const [shown, setShown] = useState(visible && !appear);
  const [gone, setGone] = useState(!shown);
  useEffect(() => {
    if (visible) {
      let inner = 0;
      const outer = requestAnimationFrame(() => {
        inner = requestAnimationFrame(() => {
          setGone(false);
          setShown(true);
        });
      });
      return () => {
        cancelAnimationFrame(outer);
        cancelAnimationFrame(inner);
      };
    }
    const timer = setTimeout(() => {
      setShown(false);
      setGone(true);
    }, exitMs);
    return () => clearTimeout(timer);
  }, [visible, exitMs]);
  return { mounted: visible || !gone, phase: !visible ? 'exiting' : shown ? 'shown' : 'entering' };
}

// Entering UI starts just above 0: it is live for screen readers and taps from its first frame, as before the fade.
const ENTERING_OPACITY = 0.01;
export const phaseOpacity = (p: Phase) => (p === 'shown' ? 1 : p === 'entering' ? ENTERING_OPACITY : 0);

export type Enter = { translateX?: number | string; translateY?: number | string; scale?: number };

/**
 * Opacity plus a move from `from` over `ms`; under reduce motion a crossfade only, never a cut. `curve` is the enter
 * curve (the dialog's bounce); exits always ease out.
 */
export function enterStyle(
  phase: Phase,
  from: Enter,
  reduced: boolean,
  ms: number,
  os = Platform.OS,
  curve: Curve = easing.enter,
): ViewStyle {
  const shown = phase === 'shown';
  const props = reduced ? ['opacity'] : ['opacity', 'transform'];
  // Shown = identity values, so CSS interpolates the same transform list both ways.
  const move = reduced ? [] : Object.entries(from).map(([k, v]) => ({ [k]: shown ? Number(k === 'scale') : v }));
  return {
    opacity: phaseOpacity(phase),
    ...(move.length ? { transform: move as ViewStyle['transform'] } : null),
    ...transition(props, ms, shown ? curve : easing.exit, os),
  };
}

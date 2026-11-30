// Lists whose rows grow in and fold away instead of jumping (design spec §9: nothing pops). A row that leaves stays
// where it was while its height and opacity run to 0; a new row opens from 0, so the rows around it glide rather than
// snap. Rows share one fixed height, which the web can transition (an auto height cannot be).
import { useEffect, useState, type ReactNode } from 'react';
import { View } from 'react-native';

import { duration, easing, EXIT_FACTOR, transition } from './motion';
import { phaseOpacity, usePresence } from './presence';
import { useGlass } from './provider';

/** `appear`: the row opens when it mounts (false for the rows of the first paint, which are simply there). */
export type Kept<T> = { key: string; item: T; leaving: boolean; appear: boolean };

/** The next rows plus the rows that just left, each left row kept right after the row it followed before. */
export function mergeKept<T>(prev: readonly Kept<T>[], next: readonly T[], keyOf: (t: T) => string): Kept<T>[] {
  const out: Kept<T>[] = next.map((item) => ({ key: keyOf(item), item, leaving: false, appear: true }));
  const present = new Set(out.map((r) => r.key));
  let at = -1;
  for (const r of prev) {
    if (present.has(r.key)) {
      at = out.findIndex((o) => o.key === r.key);
      continue;
    }
    at += 1;
    out.splice(at, 0, { ...r, leaving: true });
  }
  return out;
}

export function SmoothList<T>({
  items,
  keyOf,
  rowHeight,
  gap = 0,
  render,
}: {
  items: readonly T[];
  keyOf: (t: T) => string;
  /** Every row's height; `gap` is added below each row. */
  rowHeight: number;
  gap?: number;
  render: (item: T) => ReactNode;
}) {
  const { reduceMotion } = useGlass();
  const ms = reduceMotion ? duration.reduced : duration.medium;
  const exitMs = Math.round(ms * EXIT_FACTOR);
  const [rows, setRows] = useState<Kept<T>[]>(() => mergeKept([], items, keyOf).map((r) => ({ ...r, appear: false })));
  // New items merge in during render (React's derived-state pattern), so a moved row never paints in both places.
  const [seen, setSeen] = useState(items);
  if (seen !== items) {
    setSeen(items);
    setRows(mergeKept(rows, items, keyOf));
  }
  const leaving = rows.some((r) => r.leaving);
  useEffect(() => {
    if (!leaving) return undefined;
    const timer = setTimeout(() => setRows((prev) => prev.filter((r) => !r.leaving)), exitMs);
    return () => clearTimeout(timer);
  }, [leaving, rows, exitMs]);
  return (
    <View>
      {rows.map((r) => (
        <Row key={r.key} leaving={r.leaving} appear={r.appear} height={rowHeight + gap} ms={ms} exitMs={exitMs}>
          <View style={{ height: rowHeight }}>{render(r.item)}</View>
        </Row>
      ))}
    </View>
  );
}

function Row({
  leaving,
  appear,
  height,
  ms,
  exitMs,
  children,
}: {
  leaving: boolean;
  appear: boolean;
  height: number;
  ms: number;
  exitMs: number;
  children: ReactNode;
}) {
  const { mounted, phase } = usePresence(!leaving, exitMs, appear);
  if (!mounted) return null;
  const shown = phase === 'shown';
  const gone = phase === 'exiting';
  return (
    <View
      pointerEvents={gone ? 'none' : 'auto'}
      accessibilityElementsHidden={gone}
      importantForAccessibility={gone ? 'no-hide-descendants' : 'auto'}
      style={[
        { height: shown ? height : 0, opacity: phaseOpacity(phase), overflow: 'hidden' },
        transition(['height', 'opacity'], shown ? ms : exitMs, shown ? easing.enter : easing.exit),
      ]}
    >
      {children}
    </View>
  );
}

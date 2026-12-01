// The 검수 사인 pad: the customer signs with a finger on the leader's phone. Strokes are kept as points (signature.ts
// turns them into the stored PNG) and drawn here as short rounded segments, so no drawing module is needed.
import { useMemo, useRef, useState } from 'react';
import { PanResponder, StyleSheet, View, type LayoutChangeEvent } from 'react-native';

import { light, radii } from '@uzipsa/ui';

import type { Point, Stroke } from './signature';

/** A new point only after the finger moved this far (keeps the segment count low on a slow phone). */
const MIN_STEP = 2;
const LINE = 4;

/** One segment from `a` to `b` as a rotated bar centred between them. */
export function segmentStyle(a: Point, b: Point) {
  const len = Math.max(LINE, Math.hypot(b.x - a.x, b.y - a.y));
  const angle = Math.atan2(b.y - a.y, b.x - a.x);
  return {
    left: (a.x + b.x) / 2 - len / 2,
    top: (a.y + b.y) / 2 - LINE / 2,
    width: len,
    transform: [{ rotate: `${angle}rad` }],
  };
}

export function SignPad({
  strokes,
  onChange,
  onSize,
  onDrawing,
  label,
}: {
  strokes: Stroke[];
  onChange: (next: Stroke[]) => void;
  onSize: (w: number, h: number) => void;
  /** True while a finger is down: the screen stops scrolling so a downward stroke draws instead. */
  onDrawing?: (on: boolean) => void;
  label: string;
}) {
  const [live, setLive] = useState<Stroke | null>(null);
  const current = useRef<Stroke | null>(null);
  const latest = useRef({ strokes, onChange, onDrawing });
  latest.current = { strokes, onChange, onDrawing };
  const pan = useMemo(
    () =>
      PanResponder.create({
        onStartShouldSetPanResponder: () => true,
        onMoveShouldSetPanResponder: () => true,
        onPanResponderTerminationRequest: () => false,
        onPanResponderGrant: (e) => {
          current.current = [{ x: e.nativeEvent.locationX, y: e.nativeEvent.locationY }];
          setLive(current.current);
          latest.current.onDrawing?.(true);
        },
        onPanResponderMove: (e) => {
          const stroke = current.current;
          if (!stroke) return;
          const p = { x: e.nativeEvent.locationX, y: e.nativeEvent.locationY };
          const last = stroke[stroke.length - 1];
          if (last && Math.hypot(p.x - last.x, p.y - last.y) < MIN_STEP) return;
          current.current = [...stroke, p];
          setLive(current.current);
        },
        onPanResponderRelease: () => {
          const stroke = current.current;
          current.current = null;
          setLive(null);
          latest.current.onDrawing?.(false);
          if (stroke) latest.current.onChange([...latest.current.strokes, stroke]);
        },
        onPanResponderTerminate: () => {
          current.current = null;
          setLive(null);
          latest.current.onDrawing?.(false);
        },
      }),
    [],
  );
  const layout = (e: LayoutChangeEvent) => onSize(e.nativeEvent.layout.width, e.nativeEvent.layout.height);
  const all = live ? [...strokes, live] : strokes;
  return (
    <View
      style={s.pad}
      onLayout={layout}
      accessible
      accessibilityLabel={label}
      accessibilityHint={label}
      {...pan.panHandlers}
    >
      {all.flatMap((stroke, i) =>
        stroke.map((p, j) => (
          <View key={`${i}-${j}`} pointerEvents="none" style={[s.seg, segmentStyle(stroke[j - 1] ?? p, p)]} />
        )),
      )}
    </View>
  );
}

const s = StyleSheet.create({
  pad: {
    height: 240,
    borderRadius: radii.card,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
    overflow: 'hidden',
  },
  seg: { position: 'absolute', height: LINE, borderRadius: LINE / 2, backgroundColor: light.ink },
});

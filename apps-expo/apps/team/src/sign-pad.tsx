// The 검수 사인 pad: the customer signs with a finger on the leader's phone. Strokes are kept as points (signature.ts
// turns them into the stored PNG) and drawn here as short rounded segments, so no drawing module is needed.
import { useState } from 'react';
import { StyleSheet, View, type GestureResponderEvent, type LayoutChangeEvent } from 'react-native';

import { light, radii } from '@uzipsa/ui';

import type { Point, Stroke } from './signature';

/** A new point only after the finger moved this far (keeps the segment count low on a slow phone). */
const MIN_STEP = 2;
const LINE = 4;

/**
 * One segment from `a` to `b` as a rotated bar centred between them, one line width longer so its round ends overlap
 * the next segment's: the stroke reads as one line, not dashes.
 */
export function segmentStyle(a: Point, b: Point) {
  const len = Math.hypot(b.x - a.x, b.y - a.y) + LINE;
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
  const at = (e: GestureResponderEvent): Point => ({ x: e.nativeEvent.locationX, y: e.nativeEvent.locationY });
  // The plain responder props: the pad claims every touch that starts on it and never hands it to the scroll view.
  const responder = {
    onStartShouldSetResponder: () => true,
    onMoveShouldSetResponder: () => true,
    onResponderTerminationRequest: () => false,
    onResponderGrant: (e: GestureResponderEvent) => {
      setLive([at(e)]);
      onDrawing?.(true);
    },
    onResponderMove: (e: GestureResponderEvent) => {
      const p = at(e);
      setLive((stroke) => {
        const last = stroke?.[stroke.length - 1];
        if (!stroke || (last && Math.hypot(p.x - last.x, p.y - last.y) < MIN_STEP)) return stroke;
        return [...stroke, p];
      });
    },
    onResponderRelease: () => {
      if (live) onChange([...strokes, live]);
      setLive(null);
      onDrawing?.(false);
    },
    onResponderTerminate: () => {
      setLive(null);
      onDrawing?.(false);
    },
  };
  const layout = (e: LayoutChangeEvent) => onSize(e.nativeEvent.layout.width, e.nativeEvent.layout.height);
  const all = live ? [...strokes, live] : strokes;
  return (
    <View
      style={s.pad}
      onLayout={layout}
      accessible
      accessibilityLabel={label}
      accessibilityHint={label}
      {...responder}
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

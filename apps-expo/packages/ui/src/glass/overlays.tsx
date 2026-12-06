// Sheets and dialogs on glass. RN Modal with animationType "none": the scrim fades on its own layer, the surface
// rises or scales in, both reverse from where they are when closed mid-flight (design spec §5.2, P1-P3).
import { useEffect, useState, type ReactNode } from 'react';
import {
  Modal,
  Platform,
  Pressable,
  StyleSheet,
  View,
  type AccessibilityRole,
  type StyleProp,
  type ViewStyle,
} from 'react-native';

import { PrimaryButton, TextButton } from '../controls';
import { GlassPill } from './pill';
import { Txt } from '../text';
import { light, radii, space } from '../tokens';
import { bounce, duration, easing, EXIT_FACTOR, spring, transition } from './motion';
import { enterStyle, phaseOpacity, usePresence, type Enter, type Phase } from './presence';
import { useGlass } from './state';
import { GlassSurface } from './surface';
import type { GlassTier } from './tier';
import { scrimColor } from './tokens';

export type GlassPlacement = 'center' | 'bottom' | 'left';

const FROM: Record<GlassPlacement, Enter> = {
  center: { scale: 0.96 },
  bottom: { translateY: '100%' },
  left: { translateX: '-100%' },
};
const WEB_SCRIM_BLUR = 'blur(8px)';
const NO_BLUR = { backdropFilter: 'none' } as ViewStyle;

/** Enter and exit times of an overlay. It unmounts `exitMs` after closing, so nothing in it may run longer. */
export function overlayTimes(placement: GlassPlacement, reduceMotion: boolean) {
  const enterMs = reduceMotion
    ? duration.reduced
    : placement === 'center'
      ? spring.standard.duration
      : spring.gentle.duration;
  return { enterMs, exitMs: Math.round(enterMs * EXIT_FACTOR) };
}

/**
 * Scrim and surface of an overlay in `phase`. At most two backdrop-filter layers on the web (plan §11): a dialog's
 * blurred scrim replaces its own blur, and an overlay `stacked` over another one blurs nothing more.
 */
export function overlayStyles(
  phase: Phase,
  placement: GlassPlacement,
  tier: GlassTier,
  reduceMotion: boolean,
  stacked: boolean,
  os = Platform.OS,
): { scrim: ViewStyle; surface: ViewStyle } {
  const { enterMs, exitMs } = overlayTimes(placement, reduceMotion);
  const closing = phase === 'exiting';
  const blurScrim = tier === 'W' && placement === 'center' && !stacked;
  const scrim: ViewStyle = {
    backgroundColor: scrimColor(tier),
    opacity: phaseOpacity(phase),
    ...(blurScrim ? ({ backdropFilter: phase === 'shown' ? WEB_SCRIM_BLUR : 'blur(0px)' } as ViewStyle) : null),
    ...transition(
      blurScrim ? ['opacity', 'backdrop-filter'] : ['opacity'],
      closing ? exitMs : Math.min(duration.short, enterMs),
      easing.move,
      os,
    ),
  };
  const surface: ViewStyle = {
    // A dialog springs in; sheets and the drawer slide (an overshoot would open a gap at the screen edge).
    ...enterStyle(
      phase,
      FROM[placement],
      reduceMotion,
      closing ? exitMs : enterMs,
      os,
      placement === 'center' ? bounce.curve : easing.enter,
    ),
    ...(blurScrim || (stacked && tier === 'W') ? NO_BLUR : null),
  };
  return { scrim, surface };
}

// Glass overlays mounted right now, across the app.
let openOverlays = 0;

/** True when another glass overlay was already open as this one mounted. */
export function useStacked(mounted: boolean): boolean {
  const [seen, setSeen] = useState({ mounted: false, stacked: false });
  // Decided on the render that mounts it, from the overlays already committed.
  if (seen.mounted !== mounted) setSeen({ mounted, stacked: mounted && openOverlays > 0 });
  useEffect(() => {
    if (!mounted) return;
    openOverlays += 1;
    return () => {
      openOverlays -= 1;
    };
  }, [mounted]);
  return seen.stacked;
}

/**
 * The last non-null `value` until an overlay opened with it has faded out, then null. A parent that would mount a
 * dialog as `{x ? <D visible /> : null}` writes `{held ? <D visible={x !== null} … /> : null}` with
 * `held = useHeld(x)`: the dialog fades out instead of vanishing, and still starts fresh on the next open.
 */
export function useHeld<T>(value: T | null, placement: GlassPlacement = 'center'): T | null {
  const { reduceMotion } = useGlass();
  const { mounted } = usePresence(value !== null, overlayTimes(placement, reduceMotion).exitMs);
  const [last, setLast] = useState(value);
  if (value !== null && value !== last) setLast(value);
  return mounted ? (value ?? last) : null;
}

const ignore = () => undefined;

export function GlassModal({
  visible,
  onRequestClose,
  placement = 'center',
  onScrimPress,
  scrimLabel,
  accessibilityRole,
  gutter = space.xxl,
  style,
  children,
}: {
  visible: boolean;
  /** Android back and Escape on the web. */
  onRequestClose: () => void;
  placement?: GlassPlacement;
  /** Absent: tapping the scrim does nothing (dialogs). */
  onScrimPress?: () => void;
  scrimLabel?: string;
  accessibilityRole?: AccessibilityRole;
  /** Space around a centred dialog. */
  gutter?: number;
  style?: StyleProp<ViewStyle>;
  children: ReactNode;
}) {
  const { tier, reduceMotion } = useGlass();
  const { mounted, phase } = usePresence(visible, overlayTimes(placement, reduceMotion).exitMs);
  const stacked = useStacked(mounted);
  const closing = phase === 'exiting';
  const look = overlayStyles(phase, placement, tier, reduceMotion, stacked);
  // A closing dialog keeps showing what it showed: callers clear the state it was opened with as they close it.
  const [last, setLast] = useState(children);
  if (!closing && last !== children) setLast(children);
  return (
    <Modal
      visible={mounted}
      transparent
      animationType="none"
      // The fading Modal still holds focus and Escape on the web: neither may act on it any more.
      onRequestClose={closing ? ignore : onRequestClose}
      statusBarTranslucent
    >
      <View
        style={[s.fill, s[placement], placement === 'center' ? { padding: gutter } : null]}
        pointerEvents={closing ? 'none' : 'box-none'}
        accessibilityElementsHidden={closing}
        importantForAccessibility={closing ? 'no-hide-descendants' : 'auto'}
        aria-hidden={closing}
      >
        {onScrimPress ? (
          <Pressable
            style={[StyleSheet.absoluteFill, look.scrim]}
            accessibilityRole="button"
            accessibilityLabel={scrimLabel}
            onPress={onScrimPress}
          />
        ) : (
          <View style={[StyleSheet.absoluteFill, look.scrim]} />
        )}
        <GlassSurface
          material={placement === 'center' ? 'dialog' : 'sheet'}
          elevation={placement === 'center' ? 'e4' : 'e3'}
          // The Modal already traps focus; a scrim that closes must stay reachable (the drawer has no close button).
          accessibilityViewIsModal={!onScrimPress}
          accessibilityRole={accessibilityRole}
          style={[style, look.surface]}
        >
          {closing ? last : children}
        </GlassSurface>
      </View>
    </Modal>
  );
}

const SIDE_BY_SIDE_CHARS = 18;
/** True when the two labels do not fit side by side on a phone ("Send from office number"). */
export const stackActions = (confirm: string, cancel: string) => confirm.length + cancel.length > SIDE_BY_SIDE_CHARS;

/** ConfirmDialog on glass: same props, same layout. */
export function GlassDialog({
  visible,
  title,
  body,
  confirmLabel,
  cancelLabel,
  onConfirm,
  onCancel,
  busy = false,
  confirmDisabled = false,
  danger = false,
  children,
}: {
  visible: boolean;
  title: string;
  body?: string;
  confirmLabel: string;
  /** Left out for a notice with one way out (the confirm button closes it). */
  cancelLabel?: string;
  onConfirm: () => void;
  onCancel: () => void;
  busy?: boolean;
  confirmDisabled?: boolean;
  danger?: boolean;
  children?: ReactNode;
}) {
  const stacked = cancelLabel !== undefined && stackActions(confirmLabel, cancelLabel);
  return (
    <GlassModal visible={visible} onRequestClose={onCancel} accessibilityRole="alert" style={s.dialog}>
      <Txt variant="title">{title}</Txt>
      {body ? (
        <Txt variant="body" color={light.inkSoft}>
          {body}
        </Txt>
      ) : null}
      {children}
      {/* Two equal buttons (a real target for cancel too); long labels stack, the action on top. */}
      <View style={stacked ? s.dialogStack : s.dialogActions}>
        {cancelLabel === undefined ? null : (
          <View style={stacked ? null : s.grow}>
            <GlassPill label={cancelLabel} onPress={onCancel} disabled={busy} />
          </View>
        )}
        <View style={stacked ? null : s.grow}>
          <PrimaryButton
            label={confirmLabel}
            onPress={onConfirm}
            busy={busy}
            disabled={confirmDisabled}
            danger={danger}
          />
        </View>
      </View>
    </GlassModal>
  );
}

/** BottomSheet on glass; `side="left"` is the drawer (no title row). */
export function GlassSheet({
  visible,
  onClose,
  closeLabel,
  title,
  side = 'bottom',
  children,
}: {
  visible: boolean;
  onClose: () => void;
  /** Names the close button and the scrim. */
  closeLabel: string;
  title?: string;
  side?: 'bottom' | 'left';
  children: ReactNode;
}) {
  return (
    <GlassModal
      visible={visible}
      onRequestClose={onClose}
      placement={side}
      onScrimPress={onClose}
      scrimLabel={closeLabel}
      style={side === 'bottom' ? s.sheet : s.drawer}
    >
      {title ? (
        <View style={s.sheetHead}>
          <Txt variant="title">{title}</Txt>
          <TextButton label={closeLabel} onPress={onClose} color={light.inkSoft} />
        </View>
      ) : null}
      {children}
    </GlassModal>
  );
}

const s = StyleSheet.create({
  fill: { flex: 1 },
  center: { justifyContent: 'center' },
  bottom: { justifyContent: 'flex-end' },
  left: { alignItems: 'flex-start' },
  dialog: {
    alignSelf: 'center',
    width: '100%',
    maxWidth: 520,
    borderRadius: radii.card,
    borderCurve: 'continuous',
    padding: space.xxl,
    gap: space.md,
  },
  dialogActions: { flexDirection: 'row', alignItems: 'stretch', gap: space.md, marginTop: space.sm },
  dialogStack: { flexDirection: 'column-reverse', gap: space.sm, marginTop: space.sm },
  grow: { flex: 1 },
  sheet: {
    borderTopLeftRadius: radii.sheet,
    borderTopRightRadius: radii.sheet,
    paddingHorizontal: space.gutter,
    paddingBottom: space.xxl,
    maxHeight: '85%',
  },
  sheetHead: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', minHeight: 56 },
  // The drawer's content keeps off the screen edge and the status bar.
  drawer: { height: '100%', paddingTop: space.sm, paddingLeft: space.sm },
});

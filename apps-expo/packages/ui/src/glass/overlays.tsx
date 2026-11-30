// Sheets and dialogs on glass. RN Modal with animationType "none": the scrim fades on its own layer, the surface
// rises or scales in, both reverse from where they are when closed mid-flight (design spec §5.2, P1-P3).
import type { ReactNode } from 'react';
import {
  Modal,
  Pressable,
  StyleSheet,
  View,
  type AccessibilityRole,
  type StyleProp,
  type ViewStyle,
} from 'react-native';

import { PrimaryButton, TextButton } from '../controls';
import { Txt } from '../text';
import { light, radii, space } from '../tokens';
import { duration, easing, EXIT_FACTOR, spring, transition } from './motion';
import { enterStyle, phaseOpacity, usePresence, type Enter } from './presence';
import { useGlass } from './provider';
import { GlassSurface } from './surface';
import { scrimColor } from './tokens';

export type GlassPlacement = 'center' | 'bottom' | 'left';

const FROM: Record<GlassPlacement, Enter> = {
  center: { scale: 0.96 },
  bottom: { translateY: '100%' },
  left: { translateX: '-100%' },
};
const WEB_SCRIM_BLUR = 'blur(8px)';

export function GlassModal({
  visible,
  onRequestClose,
  placement = 'center',
  onScrimPress,
  scrimLabel,
  accessibilityRole,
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
  style?: StyleProp<ViewStyle>;
  children: ReactNode;
}) {
  const { tier, reduceMotion } = useGlass();
  const ms = placement === 'center' ? spring.standard.duration : spring.gentle.duration;
  const exitMs = Math.round((reduceMotion ? duration.reduced : ms) * EXIT_FACTOR);
  const { mounted, phase } = usePresence(visible, exitMs);
  const closing = phase === 'exiting';
  const shown = phase === 'shown';
  const blurScrim = tier === 'W' && placement === 'center';
  const scrim: ViewStyle = {
    backgroundColor: scrimColor(tier),
    opacity: phaseOpacity(phase),
    ...(blurScrim ? ({ backdropFilter: shown ? WEB_SCRIM_BLUR : 'blur(0px)' } as ViewStyle) : null),
    ...transition(blurScrim ? ['opacity', 'backdrop-filter'] : ['opacity'], duration.short, easing.move),
  };
  return (
    <Modal visible={mounted} transparent animationType="none" onRequestClose={onRequestClose} statusBarTranslucent>
      <View
        style={[s.fill, s[placement]]}
        pointerEvents={closing ? 'none' : 'box-none'}
        accessibilityElementsHidden={closing}
        importantForAccessibility={closing ? 'no-hide-descendants' : 'auto'}
        aria-hidden={closing}
      >
        {onScrimPress ? (
          <Pressable
            style={[StyleSheet.absoluteFill, scrim]}
            accessibilityRole="button"
            accessibilityLabel={scrimLabel}
            onPress={onScrimPress}
          />
        ) : (
          <View style={[StyleSheet.absoluteFill, scrim]} />
        )}
        <GlassSurface
          material={placement === 'center' ? 'dialog' : 'sheet'}
          elevation={placement === 'center' ? 'e4' : 'e3'}
          // The Modal already traps focus; a scrim that closes must stay reachable (the drawer has no close button).
          accessibilityViewIsModal={!onScrimPress}
          accessibilityRole={accessibilityRole}
          style={[style, enterStyle(phase, FROM[placement], reduceMotion, closing ? exitMs : ms)]}
        >
          {children}
        </GlassSurface>
      </View>
    </Modal>
  );
}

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
  cancelLabel: string;
  onConfirm: () => void;
  onCancel: () => void;
  busy?: boolean;
  confirmDisabled?: boolean;
  danger?: boolean;
  children?: ReactNode;
}) {
  return (
    <GlassModal visible={visible} onRequestClose={onCancel} accessibilityRole="alert" style={s.dialog}>
      <Txt variant="title">{title}</Txt>
      {body ? (
        <Txt variant="body" color={light.inkSoft}>
          {body}
        </Txt>
      ) : null}
      {children}
      <View style={s.dialogActions}>
        <TextButton label={cancelLabel} onPress={onCancel} color={light.inkSoft} disabled={busy} />
        <View style={s.grow}>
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
  center: { justifyContent: 'center', padding: space.xxl },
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
  dialogActions: { flexDirection: 'row', alignItems: 'center', gap: space.md, marginTop: space.sm },
  grow: { flex: 1 },
  sheet: {
    borderTopLeftRadius: radii.sheet,
    borderTopRightRadius: radii.sheet,
    paddingHorizontal: space.gutter,
    paddingBottom: space.xxl,
    maxHeight: '85%',
  },
  sheetHead: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', minHeight: 56 },
  drawer: { height: '100%' },
});

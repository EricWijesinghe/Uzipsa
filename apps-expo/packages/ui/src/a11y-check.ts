// Test helper (screen tests only, never bundled: not exported from the index). Every pressable a rendered screen
// shows must tell a screen reader what it is and what it says, and be big enough to hit.
import { screen } from '@testing-library/react-native';
import {
  computeAccessibleName,
  isHiddenFromAccessibility,
} from '@testing-library/react-native/dist/helpers/accessibility';
import { StyleSheet, type Insets, type ViewStyle } from 'react-native';
import type { TestInstance } from 'test-renderer';

import { MIN_TOUCH } from './tokens';

// Pressable, Touchable* and pressable Text all hand the host view these press handlers; a ScrollView has a responder
// too but is not an accessibility element. A row drawn with a Pressable but given no action (ListRow, DataRow without
// onPress) is disabled with no role: a static group a screen reader reads as one line, not a control.
const pressable = (i: TestInstance) =>
  i.props.accessible === true &&
  (typeof i.props.onClick === 'function' || typeof i.props.onResponderRelease === 'function') &&
  !(i.props.accessibilityState?.disabled === true && !i.props.accessibilityRole && !i.props.role);

// A copy key that never resolved (`cGlassOff` read out instead of the Korean).
const RAW_KEY = /^[a-z]+[A-Z][A-Za-z0-9]*$/;

function slop(h: unknown): Required<Insets> {
  if (typeof h === 'number') return { top: h, bottom: h, left: h, right: h };
  const o = (h ?? {}) as Insets;
  return { top: o.top ?? 0, bottom: o.bottom ?? 0, left: o.left ?? 0, right: o.right ?? 0 };
}

/**
 * shortcut: jest has no layout, so only a size the style states (height/minHeight, width/minWidth) is checked, and
 * hitSlop counts though the web ignores it;
 * a target sized by its padding passes. Upgrade with a web e2e run that measures boxes.
 */
function tooSmall(i: TestInstance): string | null {
  const st = (StyleSheet.flatten(i.props.style) ?? {}) as ViewStyle;
  const s = slop(i.props.hitSlop);
  const h = st.height ?? st.minHeight;
  if (typeof h === 'number' && h + s.top + s.bottom < MIN_TOUCH) return `${h + s.top + s.bottom}pt tall`;
  const w = st.width ?? st.minWidth;
  if (typeof w === 'number' && w + s.left + s.right < MIN_TOUCH) return `${w + s.left + s.right}pt wide`;
  return null;
}

/** What is wrong with each pressable under `root` (default: the rendered screen), one line each. */
export function a11yProblems(root: TestInstance | null = screen.root): string[] {
  if (!root) return [];
  const cache = new WeakMap<TestInstance, boolean>();
  const out: string[] = [];
  const found = new Set([...(pressable(root) ? [root] : []), ...root.queryAll(pressable)]);
  for (const i of found) {
    if (isHiddenFromAccessibility(i, { cache })) continue;
    const role = (i.props.accessibilityRole ?? i.props.role) as string | undefined;
    const name = computeAccessibleName(i)?.trim() ?? '';
    const what = `${role ?? 'pressable'} "${name || i.props.testID || '?'}"`;
    if (!role || role === 'none') out.push(`${what}: no accessibilityRole`);
    if (!name) out.push(`${what}: no label or text`);
    else if (RAW_KEY.test(name)) out.push(`${what}: label is a copy key, not Korean`);
    const small = tooSmall(i);
    if (small) out.push(`${what}: touch target ${small} (< ${MIN_TOUCH})`);
  }
  return out;
}

/** Throws with every problem listed; call after the screen has rendered its content. */
export function expectAccessiblePressables(root?: TestInstance | null): void {
  const found = a11yProblems(root === undefined ? screen.root : root);
  if (found.length) throw new Error(`Pressables a screen reader or a finger cannot use:\n  ${found.join('\n  ')}`);
}

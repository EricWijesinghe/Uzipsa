// Flow between screens (owner, m36: elements morph from one state to the next instead of cutting).
// Native: the platform stack (iOS push with parallax, full-width swipe-back that follows the finger; the same slide on
// Android). Web: the View Transitions API, with the tapped element named so it grows into the next screen's hero
// (matched geometry), and a cross-dissolve everywhere else. Reduce motion: a crossfade. No API: the plain change.
import { Platform, type ViewStyle } from 'react-native';

import { duration, springLinear } from './motion';

/** Stack options for every app: the iOS slide with parallax, swipe-back from anywhere on the screen, 1:1 with the finger. */
export const stackFlow = {
  animation: 'ios_from_right',
  gestureEnabled: true,
  fullScreenGestureEnabled: true,
  animationMatchesGesture: true,
} as const;

/** A modal sheet: springs up from the bottom (native sheet on iOS), dims what is behind, drags down to close. */
export const sheetFlow = { presentation: 'modal', animation: 'slide_from_bottom', gestureEnabled: true } as const;

type ViewTransition = { finished: Promise<void> };
type Doc = {
  startViewTransition?: (update: () => Promise<void> | void) => ViewTransition;
  head?: { appendChild: (n: unknown) => void };
  createElement?: (tag: string) => { id: string; textContent: string };
  getElementById?: (id: string) => unknown;
};
type Named = { style: { viewTransitionName: string } };

const doc = (): Doc | undefined => (Platform.OS === 'web' ? (globalThis as { document?: Doc }).document : undefined);

/** Name for the element both screens share: `flowName('svc-kitchen')` on the detail screen's hero. */
export const flowName = (name: string, os = Platform.OS): ViewStyle =>
  os === 'web' ? ({ viewTransitionName: name } as ViewStyle) : {};

const CSS_ID = 'uz-flow';
const ms = (n: number) => `${n}ms`;

/** The transition's look, once per page: spring geometry, a short dissolve, a crossfade only under reduce motion. */
export function flowCss(): string {
  const move = springLinear('gentle');
  return [
    `::view-transition-group(*){animation-duration:${ms(move.ms)};animation-timing-function:${move.css}}`,
    `::view-transition-old(*),::view-transition-new(*){animation-duration:${ms(duration.medium)};mix-blend-mode:normal}`,
    `::view-transition-old(root){animation:${ms(duration.medium)} ease both uz-out}`,
    `::view-transition-new(root){animation:${ms(duration.long)} cubic-bezier(.05,.7,.1,1) both uz-in}`,
    '@keyframes uz-out{to{opacity:0;transform:translateX(-6%)}}',
    '@keyframes uz-in{from{opacity:0;transform:translateX(8%)}}',
    `@media (prefers-reduced-motion: reduce){::view-transition-group(*),::view-transition-old(*),::view-transition-new(*){animation:${ms(duration.reduced)} ease both !important}::view-transition-old(*){animation-name:uz-fade-out!important}::view-transition-new(*){animation-name:uz-fade-in!important}}`,
    '@keyframes uz-fade-out{to{opacity:0}}@keyframes uz-fade-in{from{opacity:0}}',
  ].join('\n');
}

function ensureCss(d: Doc) {
  if (!d.createElement || !d.head || d.getElementById?.(CSS_ID)) return;
  const el = d.createElement('style');
  el.id = CSS_ID;
  el.textContent = flowCss();
  d.head.appendChild(el);
}

// Two frames: the router's state change has rendered when the new snapshot is taken.
const painted = () => new Promise<void>((done) => requestAnimationFrame(() => requestAnimationFrame(() => done())));

let origin: { node: Named; name: string } | null = null;

/**
 * Runs `go` (a router push) as a flow. `from` is the tapped element (`e.currentTarget` on the web) and `name` the
 * name its target carries (flowName): it grows into it, and shrinks back on `flowBack`. Elsewhere `go` runs at once.
 */
export function flowTo(go: () => void, from?: unknown, name?: string): void {
  const d = doc();
  if (!d?.startViewTransition) return go();
  ensureCss(d);
  const node = from as Named | undefined;
  const named = node?.style && name ? node : undefined;
  if (named && name) named.style.viewTransitionName = name;
  origin = named && name ? { node: named, name } : null;
  const t = d.startViewTransition(async () => {
    // The old screen stays mounted under the stack: unname it, or two elements share the name on the new page.
    if (named) named.style.viewTransitionName = '';
    go();
    await painted();
  });
  t.finished.catch(() => undefined); // a skipped transition (hidden tab, another one started) just shows the change
}

/** `go` (a router back) as a flow: the detail shrinks into the element that opened it, if that is still there. */
export function flowBack(go: () => void): void {
  const d = doc();
  if (!d?.startViewTransition) {
    origin = null;
    return go();
  }
  ensureCss(d);
  const back = origin;
  origin = null;
  const t = d.startViewTransition(async () => {
    go();
    await painted();
    if (back) back.node.style.viewTransitionName = back.name;
  });
  t.finished.then(
    () => {
      if (back) back.node.style.viewTransitionName = '';
    },
    () => undefined,
  );
}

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
  body?: unknown;
  documentElement?: { dataset?: Record<string, string | undefined> };
};
type Named = { style: { viewTransitionName: string } };

const doc = (): Doc | undefined => (Platform.OS === 'web' ? (globalThis as { document?: Doc }).document : undefined);

/** Name for the element both screens share: `flowName('svc-kitchen')` on the detail screen's hero. */
export const flowName = (name: string, os = Platform.OS): ViewStyle =>
  os === 'web' ? ({ viewTransitionName: name } as ViewStyle) : {};

const CSS_ID = 'uz-flow';
const ms = (n: number) => `${n}ms`;

/**
 * The transition's look, once per page: spring geometry for shared elements; for the page, the new screen dissolves in
 * over the old one (never both half-faded, which dips to white), sliding in like the iOS push. Back runs it in reverse
 * (the old screen on top slides away); a tab switch only dissolves. Reduce motion: a crossfade.
 */
export function flowCss(): string {
  const move = springLinear('gentle');
  const ease = 'cubic-bezier(.2,.8,.2,1)';
  const page = `${ms(duration.long)} ${ease} both`;
  return [
    `::view-transition-group(*){animation-duration:${ms(move.ms)};animation-timing-function:${move.css}}`,
    `::view-transition-old(*),::view-transition-new(*){animation-duration:${ms(duration.medium)};mix-blend-mode:normal}`,
    `::view-transition-old(root){animation:${page} uz-out}`,
    `::view-transition-new(root){animation:${page} uz-in}`,
    `:root[data-flow=back]::view-transition-old(root){z-index:1;animation:${page} uz-out-back}`,
    `:root[data-flow=back]::view-transition-new(root){animation:${page} uz-in-back}`,
    `:root[data-flow=fade]::view-transition-old(root){animation:none}`,
    `:root[data-flow=fade]::view-transition-new(root){animation:${ms(duration.medium)} ease both uz-fade-in}`,
    '@keyframes uz-out{to{transform:translateX(-10%)}}',
    '@keyframes uz-in{from{opacity:0;transform:translateX(16%)}}',
    '@keyframes uz-out-back{to{opacity:0;transform:translateX(16%)}}',
    '@keyframes uz-in-back{from{transform:translateX(-10%)}}',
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

// The new screen is in the DOM once it stops changing: a route chunk may load first, and the router renders in a
// transition. Never rAF here: the browser pauses rendering (and rAF) while this callback is pending, so waiting for a
// frame deadlocks until Chrome aborts the flow after 4 s. Timers and mutation records still run.
const QUIET = 48; // ms without a DOM change after the first one
const FIRST = 900; // ms to wait for the first change (a lazy route chunk)
const CAP = 1500; // ms at most, well under the browser's 4 s timeout
type Added = { textContent?: string | null };
type MutationRecordLike = { type: string; addedNodes?: ArrayLike<Added>; removedNodes?: ArrayLike<unknown> };
type Observer = { observe: (n: unknown, o: object) => void; disconnect: () => void };
type ObserverCtor = new (cb: (records: MutationRecordLike[]) => void) => Observer;

/**
 * True when a change shows a screen's content: words added (a pushed screen's title and body, not just its empty
 * container while the route's code still loads) or a screen taken away (back).
 */
export function showsContent(records: readonly MutationRecordLike[]): boolean {
  return records.some(
    (r) =>
      r.type === 'characterData' ||
      Array.from(r.addedNodes ?? []).some((n) => (n.textContent ?? '').trim() !== '') ||
      (r.removedNodes?.length ?? 0) > 0,
  );
}

/** Resolves once the DOM under `root` stops changing; `anyChange` false waits for content, not just a container. */
export function settled(root: unknown, anyChange = true): Promise<void> {
  const MO = (globalThis as { MutationObserver?: ObserverCtor }).MutationObserver;
  if (!MO || !root) return Promise.resolve();
  return new Promise<void>((done) => {
    let quiet: ReturnType<typeof setTimeout>;
    let seen = false;
    const finish = () => {
      clearTimeout(quiet);
      clearTimeout(cap);
      obs.disconnect();
      done();
    };
    const obs = new MO((records) => {
      seen = seen || anyChange || showsContent(records);
      if (!seen) return;
      clearTimeout(quiet);
      quiet = setTimeout(finish, QUIET);
    });
    obs.observe(root, {
      childList: true,
      subtree: true,
      characterData: true,
      attributes: true,
      attributeFilter: ['style', 'class'],
    });
    quiet = setTimeout(finish, FIRST);
    const cap = setTimeout(finish, CAP);
  });
}

let origin: { node: Named; name: string } | null = null;
let running = false; // a router call made inside a flow (flowTo(() => router.push())) must not start a second one

function run(go: () => void) {
  running = true;
  try {
    go();
  } finally {
    running = false;
  }
}

type Mode = 'push' | 'back' | 'fade';

/** One view transition: `go` runs inside it and the new snapshot waits until the DOM settles. */
function start(d: Doc, mode: Mode, go: () => void, after?: () => void): Promise<void> {
  ensureCss(d);
  const flag = d.documentElement?.dataset;
  if (flag) flag.flow = mode;
  const t = d.startViewTransition!(async () => {
    // A tab or segment switch only shows and hides what is mounted; a push waits for the new screen's words.
    const seen = settled(d.body, mode === 'fade');
    run(go);
    await seen;
    after?.();
  });
  t.finished
    .finally(() => {
      if (flag?.flow === mode) delete flag.flow;
    })
    .catch(() => undefined);
  return t.finished;
}

/**
 * Runs `go` (a router push) as a flow. `from` is the tapped element (`e.currentTarget` on the web) and `name` the
 * name its target carries (flowName): it grows into it, and shrinks back on `flowBack`. Elsewhere `go` runs at once.
 */
export function flowTo(go: () => void, from?: unknown, name?: string): void {
  const d = doc();
  if (!d?.startViewTransition || running) return go();
  const node = from as Named | undefined;
  const named = node?.style && name ? node : undefined;
  if (named && name) named.style.viewTransitionName = name;
  origin = named && name ? { node: named, name } : null;
  // The old screen stays mounted under the stack: unname it, or two elements share the name on the new page.
  const unname = () => {
    if (named) named.style.viewTransitionName = '';
  };
  start(d, 'push', () => {
    unname();
    go();
  }).catch(() => undefined); // a skipped transition (hidden tab, another one started) just shows the change
}

/** `go` (a router back) as a flow: the detail shrinks into the element that opened it, if that is still there. */
export function flowBack(go: () => void): void {
  const d = doc();
  if (!d?.startViewTransition || running) {
    if (!running) origin = null;
    return go();
  }
  const back = origin;
  origin = null;
  const rename = () => {
    if (back) back.node.style.viewTransitionName = back.name;
  };
  start(d, 'back', go, rename).then(
    () => {
      if (back) back.node.style.viewTransitionName = '';
    },
    () => undefined,
  );
}

/** A switch between sibling pages (tabs, segments): the new page dissolves in over the old one. */
export function flowFade(go: () => void): void {
  const d = doc();
  if (!d?.startViewTransition || running) return go();
  start(d, 'fade', go).catch(() => undefined);
}

const FORWARD = new Set(['push', 'navigate', 'replace', 'dismissTo']);
const BACKWARD = new Set(['back', 'dismiss', 'dismissAll']);

/**
 * The app's router with every screen change as a flow on the web (react-native-web has no stack animation), so a
 * plain `router.push` slides and dissolves like the native stack. Native: the router itself (the platform animates).
 */
export function withFlow<R extends object>(r: R, os = Platform.OS): R {
  if (os !== 'web') return r;
  return new Proxy(r, {
    get(target, key) {
      const v = (target as Record<string | symbol, unknown>)[key];
      if (typeof v !== 'function') return v;
      const call = (...a: unknown[]) => (v as (...x: unknown[]) => unknown).apply(target, a);
      if (typeof key === 'string' && FORWARD.has(key)) return (...a: unknown[]) => flowTo(() => void call(...a));
      if (typeof key === 'string' && BACKWARD.has(key)) return (...a: unknown[]) => flowBack(() => void call(...a));
      return call;
    },
  });
}

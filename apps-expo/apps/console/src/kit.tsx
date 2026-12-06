// Small building blocks every console screen shares: queries under the `admin` key (realtime refetches them),
// actions that ask for the password when the server wants it and report with a toast, labelled form fields, cards.

import { useInfiniteQuery, useQuery, useQueryClient, type UseQueryResult } from '@tanstack/react-query';
import { router, useLocalSearchParams } from 'expo-router';
import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import {
  ActivityIndicator,
  Linking,
  ScrollView,
  StyleSheet,
  Switch,
  View,
  useWindowDimensions,
  type TextInputProps,
  type ViewStyle,
} from 'react-native';

import { adminFeatures, isApiError, queryKeys, useApi, type AdminFeatures, type Api, type Page } from '@uzipsa/api';
import { useT, type MessageKey } from '@uzipsa/i18n';
import { ErrorRetry, Field, SecondaryButton, Txt, light, radii, space, useFill, useToast } from '@uzipsa/ui';
import {
  EXIT_FACTOR,
  GlassPanel,
  GlassToggle,
  distance,
  duration,
  enterStyle,
  flowBack,
  flowFade,
  flowTo,
  useGlass,
  usePresence,
} from '@uzipsa/ui/src/glass';

import { useStepUp } from './stepup';

/** Below this width the sidebar is a drawer and list -> detail opens in place of the list. */
export const WIDE = 900;
/** The selected nav row's label: ink, bold, on the selection tint (design v1.9 console menu). */
export const NAV_ON_TEXT = light.ink;
export const useWide = () => useWindowDimensions().width >= WIDE;

/** "2026.11.26 14:05" / "Nov 26, 2026, 2:05 PM" in Seoul time; the raw text when it does not parse. */
export function auditStamp(iso: string, lang: 'ko' | 'en' = 'ko'): string {
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return iso;
  const seoul = ms + 9 * 3_600_000;
  if (lang === 'en') {
    return new Intl.DateTimeFormat('en-US', {
      month: 'short',
      day: 'numeric',
      year: 'numeric',
      hour: 'numeric',
      minute: '2-digit',
      timeZone: 'UTC',
    }).format(seoul);
  }
  const k = new Date(seoul).toISOString();
  return `${k.slice(0, 4)}.${k.slice(5, 7)}.${k.slice(8, 10)} ${k.slice(11, 16)}`;
}

/** "2026.11.26" / "Nov 26, 2026": the day part of {@link auditStamp}, the one date form across the console. */
export function dayStamp(iso: string, lang: 'ko' | 'en' = 'ko'): string {
  const full = auditStamp(iso, lang);
  if (full === iso) return iso;
  return lang === 'en' ? full.replace(/,\s*\d{1,2}:\d{2}\s*[AP]M$/, '') : full.slice(0, 10);
}

/** "Android" / "iPhone": the phone the app reported ("android 35"), without its system version. */
export const deviceKind = (label: string) =>
  /^android\b/i.test(label) ? 'Android' : /^ios\b/i.test(label) ? 'iPhone' : label;

/** Every console query lives under `['admin', …]`: one realtime event refetches them all, as the Flutter console did. */
export const adminKey = (...parts: unknown[]) => [...queryKeys.admin, ...parts];

export function useAdmin<T>(parts: unknown[], load: (api: Api) => Promise<T>, enabled = true) {
  const api = useApi();
  return useQuery({ queryKey: adminKey(...parts), queryFn: () => load(api), enabled });
}

/** Developer settings are closed to this viewer: anyone but the developer (the lock is permanent, not a switch). */
export const devLocked = (f: AdminFeatures | undefined) => f !== undefined && f.viewer_is_developer !== true;

/** {@link devLocked} for the signed-in viewer. Until the switches load (or if they fail) nothing is hidden: the server decides. */
export function useDevLock(): boolean {
  return devLocked(useAdmin(['features'], adminFeatures).data);
}

/** A cursor-paged list (`X-Next-Cursor`). Rows of every loaded page, in order. */
export function useAdminPages<T>(parts: unknown[], load: (api: Api, cursor: string | null) => Promise<Page<T>>) {
  const api = useApi();
  const q = useInfiniteQuery({
    queryKey: adminKey(...parts),
    queryFn: ({ pageParam }) => load(api, pageParam),
    initialPageParam: null as string | null,
    getNextPageParam: (last) => last.next,
  });
  return { ...q, rows: q.data?.pages.flatMap((p) => p.items) ?? [] };
}

/** Spinner while loading, error with retry, then the content. */
export function Loaded<T>({ query, children }: { query: UseQueryResult<T>; children: (data: T) => ReactNode }) {
  const { t, error } = useT();
  if (query.isPending) {
    return (
      <View style={s.center}>
        <ActivityIndicator color={light.brand} accessibilityLabel={t('loading')} />
      </View>
    );
  }
  if (query.isError) {
    return <ErrorRetry message={error(query.error)} retryLabel={t('retry')} onRetry={() => void query.refetch()} />;
  }
  return <>{children(query.data)}</>;
}

/** "더 보기" under a paged list while there is a next page. */
export function MoreButton({
  pages,
}: {
  pages: { hasNextPage: boolean; isFetchingNextPage: boolean; fetchNextPage: () => unknown };
}) {
  const { t } = useT();
  if (!pages.hasNextPage) return null;
  return (
    <View style={s.more}>
      <SecondaryButton
        label={t('loadMore')}
        onPress={() => void pages.fetchNextPage()}
        disabled={pages.isFetchingNextPage}
      />
    </View>
  );
}

export interface RunOptions {
  /** Toast after success. */
  done?: MessageKey;
  /** Own message for some failures; null falls back to the error copy, '' shows nothing (the screen handles it). */
  failure?: (e: unknown) => string | null;
  /** Ask for the password before the call (developer server jobs), not only after a `stepup_required`. */
  stepUpFirst?: boolean;
}

/**
 * Runs a console action: through the password step-up (the server decides which calls need it), then refetches the
 * admin queries and shows `done`; a failure shows its message. Resolves to the result, or undefined after a failure.
 */
export function useRun() {
  const stepUp = useStepUp();
  const toast = useToast();
  const queryClient = useQueryClient();
  const { t, error } = useT();
  const [busy, setBusy] = useState(false);
  const run = async <T,>(action: () => Promise<T>, opts: RunOptions = {}): Promise<T | undefined> => {
    setBusy(true);
    try {
      const out = await stepUp(action, opts.stepUpFirst);
      void queryClient.invalidateQueries({ queryKey: queryKeys.admin });
      if (opts.done) toast(t(opts.done));
      return out;
    } catch (e) {
      // A closed browser prompt (passkeys) is the user's choice, not a failure.
      if (isApiError(e, 'cancelled')) return undefined;
      const message = opts.failure?.(e) ?? error(e);
      if (message) toast(message);
      return undefined;
    } finally {
      setBusy(false);
    }
  };
  return { run, busy };
}

/** Field with its label above; the label is also what screen readers hear. */
export function LabeledField({ label, hint, ...props }: TextInputProps & { label: string; hint?: string }) {
  return (
    <View style={s.field}>
      <Txt variant="label" color={light.inkSoft}>
        {label}
      </Txt>
      <Field accessibilityLabel={label} {...props} />
      {hint ? (
        <Txt variant="small" color={light.inkMuted}>
          {hint}
        </Txt>
      ) : null}
    </View>
  );
}

export function ToggleRow({
  label,
  hint,
  value,
  onChange,
  disabled = false,
}: {
  label: string;
  hint?: string;
  value: boolean;
  onChange: (on: boolean) => void;
  disabled?: boolean;
}) {
  const { fill } = useFill();
  const { tier } = useGlass();
  return (
    <View style={s.toggle}>
      <View style={s.grow}>
        <Txt>{label}</Txt>
        {hint ? (
          <Txt variant="small" color={light.inkMuted}>
            {hint}
          </Txt>
        ) : null}
      </View>
      {tier !== 'S' ? (
        <GlassToggle accessibilityLabel={label} value={value} onValueChange={onChange} disabled={disabled} />
      ) : (
        <Switch
          accessibilityLabel={label}
          value={value}
          onValueChange={onChange}
          disabled={disabled}
          trackColor={{ true: fill, false: light.switchOff }}
          thumbColor={light.surface}
          {...{ activeThumbColor: light.surface }}
        />
      )}
    </View>
  );
}

/** White card with a hairline border and an optional title; a liquid glass card while the console shows glass. */
export function Card({ title, children, right }: { title?: string; children: ReactNode; right?: ReactNode }) {
  const { tier } = useGlass();
  const body = (
    <>
      {title || right ? (
        <View style={s.cardHead}>
          {title ? (
            <Txt variant="titleSmall" weight="700" accessibilityRole="header" style={s.cardTitle}>
              {title}
            </Txt>
          ) : null}
          {right}
        </View>
      ) : null}
      {children}
    </>
  );
  return tier === 'S' ? <View style={s.card}>{body}</View> : <GlassPanel>{body}</GlassPanel>;
}

/**
 * Mounts `children` with a fade and a short rise and lets them fade out before unmounting, instead of a cut (design
 * spec 9); under reduce motion a 150 ms crossfade. Children rendered while `show` is false are what fades out.
 */
export function Reveal({ show, children, style }: { show: boolean; children: ReactNode; style?: ViewStyle }) {
  const { reduceMotion } = useGlass();
  const ms = reduceMotion ? duration.reduced : duration.short;
  const { mounted, phase } = usePresence(show, Math.round(ms * EXIT_FACTOR));
  if (!mounted) return null;
  return <View style={[style, enterStyle(phase, { translateY: distance.nudge }, reduceMotion, ms)]}>{children}</View>;
}

/** The last non-null `value`, so a panel inside a closing {@link Reveal} keeps its content while it fades out. */
export function useLast<T>(value: T | null): T | null {
  const [last, setLast] = useState(value);
  if (value !== null && value !== last) setLast(value);
  return value ?? last;
}

/**
 * `render(value)` that crossfades when `value` changes: the old view fades out, then the new one fades in (design
 * spec 9), never a cut; under reduce motion a 150 ms crossfade. `fill` for a page body that scrolls.
 */
export function Swap<K>({ value, render, fill = false }: { value: K; render: (v: K) => ReactNode; fill?: boolean }) {
  const { reduceMotion } = useGlass();
  const ms = reduceMotion ? duration.reduced : duration.short;
  const [shown, setShown] = useState(value);
  const { mounted, phase } = usePresence(value === shown, Math.round(ms * EXIT_FACTOR));
  if (!mounted && value !== shown) setShown(value);
  if (!mounted) return null;
  return (
    <View style={[fill ? s.fill : null, enterStyle(phase, { translateY: distance.nudge }, reduceMotion, ms)]}>
      {render(shown)}
    </View>
  );
}

/** The previous (Flutter) console, same origin and sign-in: 파트너 until this console has it. */
export const LEGACY_CONSOLE = '/admin-legacy/';
export const openLegacyConsole = () => void Linking.openURL(LEGACY_CONSOLE);

/** The developer closed the previous console (feature.legacy_admin_off): its links go. */
export const useLegacyClosed = () => useAdmin(['features'], adminFeatures).data?.features?.legacy_admin_off === true;

/** One-line note plus a button to the previous console, for screens this console does not have yet. `centered` under
 * the centred empty-state art. */
export function LegacyConsoleLink({ centered = false }: { centered?: boolean }) {
  const { t } = useT();
  if (useLegacyClosed()) return null;
  return (
    <View style={[s.legacy, centered ? s.legacyCentered : null]}>
      <Txt variant="small" color={light.inkMuted} style={centered ? s.textCentered : null}>
        {t('legacyConsoleHint')}
      </Txt>
      <SecondaryButton label={t('legacyConsole')} onPress={openLegacyConsole} />
    </View>
  );
}

/**
 * Phone only: a screen that opens a detail in place of its list (a chat thread, a booking) says so here, and the
 * page hint above it steps aside so the detail starts at the top.
 */
export const DetailOpenContext = createContext<(open: boolean) => void>(() => undefined);

export function useDetailOpen(open: boolean) {
  const setOpen = useContext(DetailOpenContext);
  useEffect(() => {
    setOpen(open);
    return () => setOpen(false);
  }, [open, setOpen]);
}

/**
 * The open detail of a list screen (a thread, a booking, a customer) lives in the address as `?name=id`: opening one
 * is a step in the browser's history, so back (the browser's, the phone's or the screen's own) returns to the list
 * instead of leaving the section. On a phone the detail slides in over the list and slides away on back; side by
 * side on a wide screen it dissolves in.
 */
export function useDetailParam(
  name: string,
  path: string,
  wide: boolean,
): [string | undefined, (id: string) => void, () => void] {
  const linked = useLocalSearchParams<Record<string, string | undefined>>()[name] || undefined;
  const [id, setId] = useState(linked);
  const [seen, setSeen] = useState(linked);
  const pushed = useRef(false);
  // The address changed under the screen (browser or phone back, a link): the screen follows it (set while
  // rendering, React's way to follow a changed input without an extra pass).
  if (seen !== linked) {
    setSeen(linked);
    setId(linked);
  }
  const open = (next: string) => {
    if (next === id) return;
    const go = () => {
      setId(next);
      pushed.current = true;
      router.push(`${path}?${name}=${encodeURIComponent(next)}` as never);
    };
    if (wide) flowFade(go);
    else flowTo(go);
  };
  const close = () => {
    const was = pushed.current;
    pushed.current = false;
    flowBack(() => {
      setId(undefined);
      // Opened by a link (no step of ours to go back to): the list replaces it.
      if (was) router.back();
      else router.replace(path as never);
    });
  };
  return [id, open, close];
}

/** Scrolling page body under the page title's left edge, at most `max` wide. */
export function Screen({ children, max = 920 }: { children: ReactNode; max?: number }) {
  return (
    <ScrollView contentContainerStyle={s.page}>
      <View style={[s.pageInner, { maxWidth: max }]}>{children}</View>
    </ScrollView>
  );
}

/** Long dialog content scrolls inside the dialog instead of running off the screen. */
export function DialogScroll({ children }: { children: ReactNode }) {
  return (
    <ScrollView style={s.dialogScroll} contentContainerStyle={s.dialogBody}>
      {children}
    </ScrollView>
  );
}

export const Muted = ({ children }: { children: string }) => (
  <Txt variant="small" color={light.inkMuted}>
    {children}
  </Txt>
);

/** Whole number typed in a field; null when empty or not a number. */
export function toInt(text: string): number | null {
  const v = text.trim().replace(/,/g, '');
  return /^-?\d+$/.test(v) ? Number(v) : null;
}

/** Plain `{ko, en}` text map or a bare string -> the text for `lang` (Korean first). */
export function localized(v: unknown, lang: string): string {
  if (typeof v === 'string') return v;
  if (v && typeof v === 'object') {
    const m = v as Record<string, unknown>;
    const pick = m[lang] ?? m.ko ?? Object.values(m)[0];
    return typeof pick === 'string' ? pick : '';
  }
  return '';
}

export const str = (v: unknown) => (v === null || v === undefined ? '' : String(v));

export const s = StyleSheet.create({
  fill: { flex: 1 },
  center: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: space.xxl },
  more: { alignItems: 'center', padding: space.lg },
  legacy: { alignItems: 'flex-start', gap: space.sm, paddingVertical: space.sm },
  legacyCentered: { alignItems: 'center' },
  textCentered: { textAlign: 'center' },
  field: { gap: space.xs },
  toggle: { flexDirection: 'row', alignItems: 'center', gap: space.md, minHeight: 44 },
  grow: { flex: 1 },
  card: {
    gap: space.sm,
    padding: space.lg,
    borderRadius: radii.card,
    borderWidth: 1,
    borderColor: light.line,
    backgroundColor: light.surface,
  },
  cardHead: { flexDirection: 'row', alignItems: 'center', gap: space.md },
  // minWidth 0: a long title wraps instead of pushing the pill or actions past the card edge.
  cardTitle: { flex: 1, minWidth: 0 },
  page: { padding: space.xl },
  pageInner: { width: '100%', gap: space.lg },
  row: { flexDirection: 'row', alignItems: 'center', gap: space.md, flexWrap: 'wrap' },
  dialogScroll: { maxHeight: 520 },
  dialogBody: { gap: space.sm },
});

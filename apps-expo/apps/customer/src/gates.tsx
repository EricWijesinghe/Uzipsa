// What the app checks before any screen (M1): the brand (fill colour, tagline), the store version floor and the
// maintenance switch the owner sets in the console, and error reports to /client-errors.

import { useQuery } from '@tanstack/react-query';
import Constants from 'expo-constants';
import { createContext, useContext, useEffect, type ReactNode } from 'react';
import { Linking, Platform, StyleSheet, View } from 'react-native';

import { getBrand, getConfig, reportClientError, secureStorageReady, useApi, type Api } from '@uzipsa/api';
import { BrandNameProvider, useT } from '@uzipsa/i18n';
import { FillProvider, ownerFill, PrimaryButton, SecondaryButton, Txt, light, space } from '@uzipsa/ui';

/** The store version of this build (app.config.ts `version`); OTA updates keep it. */
export const APP_VERSION = Constants.expoConfig?.version ?? '0.0.0';
/** The surface name /client-errors knows for this platform. */
const SURFACE = Platform.OS === 'ios' ? 'ios' : Platform.OS === 'android' ? 'android' : 'web';
const CONFIG_STALE_MS = 5 * 60_000;
export const BRAND_KEY = ['brand'] as const;
export const CONFIG_KEY = ['config'] as const;

type Brand = {
  name?: unknown;
  name_en?: unknown;
  primary_color?: unknown;
  fill_color?: unknown;
  tagline?: unknown;
  app_store_url?: unknown;
  play_store_url?: unknown;
};
type Config = {
  maintenance?: { on?: unknown; message?: unknown };
  app_versions?: { customer?: { min_app_version?: unknown } };
  booking?: { consult_first?: unknown };
};

const text = (v: unknown) => (typeof v === 'string' && v.trim() !== '' ? v.trim() : null);

/** True when `version` (1.2.3) is older than `floor`; a missing or malformed floor never blocks. */
export function isBelow(version: string, floor: unknown): boolean {
  if (typeof floor !== 'string' || !/^\d+(\.\d+){0,2}$/.test(floor)) return false;
  const parts = (v: string) => [...v.split('.').map((n) => Number(n) || 0), 0, 0].slice(0, 3);
  const [a, b] = [parts(version), parts(floor)];
  for (let i = 0; i < 3; i += 1) if (a[i] !== b[i]) return (a[i] ?? 0) < (b[i] ?? 0);
  return false;
}

export const useBrand = () => {
  const api = useApi();
  return useQuery({ queryKey: BRAND_KEY, queryFn: () => getBrand(api) as Promise<Brand>, staleTime: CONFIG_STALE_MS });
};

const TaglineContext = createContext<string | null>(null);

/** The business's one-line introduction from the console (설정 · 한 줄 소개), DODA's 우리들의 집사 until it loads. */
export function useTagline(): string {
  const { t } = useT();
  return useContext(TaglineContext) ?? t('uzipsaTagline');
}

/** Supplies the business name, the console's fill colour (with a readable label colour) and tagline to every screen. */
export function BrandProvider({ children }: { children: ReactNode }) {
  const brand = useBrand().data;
  return (
    <BrandNameProvider ko={text(brand?.name)} en={text(brand?.name_en)}>
      <FillProvider fill={ownerFill(brand)}>
        <TaglineContext.Provider value={text(brand?.tagline)}>{children}</TaglineContext.Provider>
      </FillProvider>
    </BrandNameProvider>
  );
}

/**
 * Owner switch `booking.consult_first`: on or missing (the Uzipsa default), the last booking step asks for a
 * consultation; off, the customer sees the final price and pays at once.
 */
export function useConsultFirst(): boolean {
  const api = useApi();
  const config = useQuery({
    queryKey: CONFIG_KEY,
    queryFn: () => getConfig(api) as Promise<Config>,
    staleTime: CONFIG_STALE_MS,
  });
  return config.data?.booking?.consult_first !== false;
}

/**
 * Stops the app below the console's minimum version (B5: the store link, nothing else) and while maintenance is on.
 * When /config cannot be read the app goes on: the server still refuses what maintenance blocks.
 */
export function AppGates({ children, version = APP_VERSION }: { children: ReactNode; version?: string }) {
  const { t } = useT();
  const api = useApi();
  const config = useQuery({
    queryKey: CONFIG_KEY,
    queryFn: () => getConfig(api) as Promise<Config>,
    staleTime: CONFIG_STALE_MS,
  });
  const brand = useBrand().data;
  const c = config.data;
  // Plain http on a LAN address cannot keep a sign-in (web only; phones always can).
  if (!secureStorageReady()) return <Notice title={t('webInsecureTitle')} body={t('webInsecureBody')} />;
  // The web build is always the server's own: only store installs can be too old.
  if (Platform.OS !== 'web' && isBelow(version, c?.app_versions?.customer?.min_app_version)) {
    const store = text(Platform.OS === 'ios' ? brand?.app_store_url : brand?.play_store_url);
    return (
      <Notice title={t('uUpdateRequiredTitle')} body={store ? t('uUpdateRequiredBody') : t('uUpdateStoreMissing')}>
        {store ? <PrimaryButton label={t('uUpdateStore')} onPress={() => void Linking.openURL(store)} /> : null}
      </Notice>
    );
  }
  if (c?.maintenance?.on === true) {
    return (
      <Notice title={t('uMaintenanceTitle')} body={text(c.maintenance.message) ?? t('uMaintenanceBody')}>
        <SecondaryButton label={t('retry')} onPress={() => void config.refetch()} />
      </Notice>
    );
  }
  return <>{children}</>;
}

function Notice({ title, body, children }: { title: string; body: string; children?: ReactNode }) {
  return (
    <View style={s.notice}>
      <Txt variant="headline" style={s.center}>
        {title}
      </Txt>
      <Txt color={light.inkSoft} style={s.center} accessibilityRole="alert">
        {body}
      </Txt>
      {children}
    </View>
  );
}

// ---- error reports ----

const MAX_MESSAGE = 1000;
const MAX_STACK = 4000;
/** Reports per app run: a render loop must not flood the server (which caps reports globally). */
const MAX_REPORTS = 20;
const sent = new Set<string>();

/** Sends one error to /client-errors, once per message per run. A failed report is dropped. */
export function reportError(api: Api, error: unknown, version: string = APP_VERSION): void {
  const e = error instanceof Error ? error : new Error(String(error));
  const message = (e.message || e.name).slice(0, MAX_MESSAGE);
  if (sent.has(message) || sent.size >= MAX_REPORTS) return;
  sent.add(message);
  const report = { app: SURFACE, version, message, stack: (e.stack ?? '').slice(0, MAX_STACK) };
  void reportClientError(api, report).catch(() => undefined);
}

/** Tests start each case with no reports sent. */
export const resetReports = () => sent.clear();

type ErrorUtilsLike = {
  getGlobalHandler: () => (error: unknown, fatal?: boolean) => void;
  setGlobalHandler: (handler: (error: unknown, fatal?: boolean) => void) => void;
};

/** Reports uncaught errors: React Native's global handler (kept and called after), or the page's error events. */
export function installErrorReporting(api: Api, version: string = APP_VERSION): void {
  const errorUtils = (globalThis as { ErrorUtils?: ErrorUtilsLike }).ErrorUtils;
  if (errorUtils) {
    const previous = errorUtils.getGlobalHandler();
    errorUtils.setGlobalHandler((error, fatal) => {
      reportError(api, error, version);
      previous(error, fatal);
    });
    return;
  }
  if (typeof window === 'undefined' || typeof window.addEventListener !== 'function') return;
  window.addEventListener('error', (ev) => reportError(api, ev.error ?? ev.message, version));
  window.addEventListener('unhandledrejection', (ev) => reportError(api, ev.reason, version));
}

/** The root error boundary's screen: reports the render error and offers to try again. */
export function CrashScreen({ api, error, retry }: { api: Api; error: Error; retry: () => void }) {
  const { t } = useT();
  useEffect(() => reportError(api, error), [api, error]);
  return (
    <Notice title={t('crashTitle')} body={t('errorGeneric')}>
      <PrimaryButton label={t('retry')} onPress={retry} />
    </Notice>
  );
}

const s = StyleSheet.create({
  notice: {
    flex: 1,
    justifyContent: 'center',
    gap: space.lg,
    padding: space.xxl,
    backgroundColor: light.surface,
  },
  center: { textAlign: 'center' },
});

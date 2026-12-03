import type { ExpoConfig } from 'expo/config';

import { DESK_COLLECTED, privacyManifest } from '../team/privacy-manifest';
import { variantOf, type Variant } from './variants';

type Env = Record<string, string | undefined>;

/** Store ids per native variant. The server names the same ids in its passkey files (AppLinks.CONSOLE_*_IDS). */
export const APP_IDS: Record<Exclude<Variant, 'web' | 'developer'>, string> = {
  staff: 'kr.co.uzipsa.console',
  admin: 'kr.co.uzipsa.admin',
};

/** The served console: web only, under /admin/ on the API's own origin. Unchanged by the native variants. */
const WEB: ExpoConfig = {
  name: '우집사 운영 콘솔',
  slug: 'uzipsa-console',
  scheme: 'uzipsa-console',
  version: '3.0.0',
  userInterfaceStyle: 'light',
  platforms: ['web'],
  web: {
    output: 'single',
    lang: 'ko', // Korean UI: screen readers pick a Korean voice
    bundler: 'metro',
  },
  plugins: ['expo-router'],
  experiments: {
    baseUrl: '/admin',
    typedRoutes: false,
  },
};

/** The developer console: the same web build under /dev/, served only on the developer host (deploy/Caddyfile). */
const DEVELOPER: ExpoConfig = {
  ...WEB,
  name: '우집사 개발자 콘솔',
  slug: 'uzipsa-dev-console',
  experiments: { ...WEB.experiments, baseUrl: '/dev' },
};

/**
 * The work host the app talks to and keeps passkeys for: EXPO_PUBLIC_API_BASE, https only (passkeys and the
 * well-known files need it), so even a test build points at a real https work host.
 */
export function workHost(env: Env): string {
  const m = /^https:\/\/([a-z0-9.-]+)(:\d+)?\/?$/i.exec(env.EXPO_PUBLIC_API_BASE?.trim() ?? '');
  if (!m?.[1]) throw new Error('the console apps need an https EXPO_PUBLIC_API_BASE (the work host)');
  return m[1].toLowerCase();
}

const NAMES = {
  staff: { ascii: 'UzipsaConsole', ko: '우집사 상담', en: 'Uzipsa Desk' },
  admin: { ascii: 'UzipsaAdmin', ko: '우집사 관리', en: 'Uzipsa Admin' },
} as const;

/**
 * The console build for APP_VARIANT (variants.js): `web` as served today; `staff` for iOS and Android stores;
 * `admin` for Android only, as a Managed Google Play private app (docs/store/console-apps.md). White theme only, no OTA,
 * no push. Version and build numbers come from EAS (eas.json, remote version source).
 */
export function buildConfig(env: Env): ExpoConfig {
  const variant = variantOf(env);
  if (variant === 'web') return WEB;
  if (variant === 'developer') return DEVELOPER;
  const id = APP_IDS[variant];
  const host = workHost(env);
  const name = NAMES[variant];
  return {
    // ASCII: Xcode derives the project name from it; the home-screen name comes from the locales.
    name: name.ascii,
    slug: `uzipsa-${variant === 'staff' ? 'console' : 'admin'}`,
    scheme: `uzipsa-${variant}`,
    version: '1.0.0',
    orientation: 'default',
    userInterfaceStyle: 'light',
    platforms: variant === 'staff' ? ['ios', 'android'] : ['android'],
    updates: { enabled: false },
    ios: {
      bundleIdentifier: id,
      appleTeamId: '283BFNU8GR',
      deploymentTarget: '16.4',
      icon: '../team/assets/icon.png', // the Uzipsa mark, as the team and customer apps
      supportsTablet: false,
      // Passkeys made on the work host (web console, Safari) sign in here; the server serves the matching file.
      associatedDomains: [`webcredentials:${host}`],
      privacyManifests: privacyManifest(DESK_COLLECTED),
      infoPlist: {
        CFBundleDisplayName: name.ko,
        ITSAppUsesNonExemptEncryption: false,
        NSAppTransportSecurity: { NSAllowsArbitraryLoads: false },
      },
    },
    android: {
      package: id,
      icon: '../team/assets/icon.png',
      adaptiveIcon: { foregroundImage: '../team/assets/android-icon-foreground.png', backgroundColor: '#3575E8' },
      permissions: [],
      // Sessions live in the Keystore, which never comes back from a cloud backup.
      allowBackup: false,
    },
    locales: {
      ko: { ios: { CFBundleDisplayName: name.ko }, android: { app_name: name.ko } },
      en: { ios: { CFBundleDisplayName: name.en }, android: { app_name: name.en } },
    },
    // M10.2 app lock: the session's PIN or Face ID / fingerprint unlock (secure-store item behind the OS prompt).
    plugins: [
      'expo-router',
      ['expo-secure-store', { faceIDPermission: '앱 잠금을 Face ID로 풀려면 필요해요.' }],
      ['expo-local-authentication', { faceIDPermission: '앱 잠금을 Face ID로 풀려면 필요해요.' }],
    ],
    experiments: { typedRoutes: false },
    extra: {
      appVariant: variant,
      eas: { projectId: env.EAS_PROJECT_ID?.trim() || env.EAS_BUILD_PROJECT_ID },
    },
  };
}

export default buildConfig(process.env);

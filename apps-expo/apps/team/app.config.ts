import type { ExpoConfig } from 'expo/config';

import { privacyManifest, TEAM_COLLECTED } from './privacy-manifest';

type Env = Record<string, string | undefined>;

/** Default store id. The owner may reuse the retired partner listing instead (plan §10 Q8): TEAM_APP_ID sets it. */
export const DEFAULT_APP_ID = 'kr.co.uzipsa.team';
/** Play's ceiling for versionCode, as in the customer app. */
const PLAY_MAX_VERSION_CODE = 2_100_000_000;

const isStoreBuild = (env: Env) => env.EAS_BUILD_PROFILE === 'production';

/** Reverse-DNS id for both stores: lowercase segments of letters, digits and '_', at least two dots' worth. */
export function appId(env: Env): string {
  const id = env.TEAM_APP_ID?.trim() || DEFAULT_APP_ID;
  if (!/^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){2,}$/.test(id)) throw new Error(`TEAM_APP_ID ${id} is not a bundle id`);
  return id;
}

/** CI passes BUILD_NUMBER (whole minutes since 2026-01-01, as the customer app); unset leaves the default. */
export function buildNumber(env: Env): number | undefined {
  const raw = env.BUILD_NUMBER?.trim();
  if (!raw) return undefined;
  const n = Number(raw);
  if (!/^\d+$/.test(raw) || n < 1 || n > PLAY_MAX_VERSION_CODE)
    throw new Error(`BUILD_NUMBER ${raw} is not a build number`);
  return n;
}

/** Plain http only for a non-store build pointed at an http server (a local server, the emulator's 10.0.2.2). */
export const allowsCleartext = (env: Env) =>
  !isStoreBuild(env) && /^http:\/\//.test(env.EXPO_PUBLIC_API_BASE?.trim() ?? '');

/**
 * The team app for DODA's team leaders and workers (M3.1): iOS and Android only, white theme only. Per-install values
 * (API address, store id, EAS project) come from the environment. No OTA and no push yet (M3.2, M3.5).
 */
export function buildConfig(env: Env): ExpoConfig {
  const id = appId(env);
  const build = buildNumber(env);
  if (isStoreBuild(env) && !/^https:\/\/[^/]+/.test(env.EXPO_PUBLIC_API_BASE?.trim() ?? ''))
    throw new Error('store builds need an https EXPO_PUBLIC_API_BASE (the work host)');
  return {
    // ASCII: Xcode derives the project name from it; the home-screen name comes from the locales.
    name: 'UzipsaTeam',
    slug: 'uzipsa-team',
    scheme: 'uzipsa-team',
    version: '1.0.0',
    orientation: 'portrait',
    userInterfaceStyle: 'light',
    platforms: ['ios', 'android'],
    updates: { enabled: false },
    ios: {
      bundleIdentifier: id,
      appleTeamId: '283BFNU8GR',
      buildNumber: build === undefined ? undefined : String(build),
      deploymentTarget: '16.4',
      icon: './assets/icon.png', // 1024 px, no alpha (App Store rule); the Uzipsa mark, as the customer app
      supportsTablet: false,
      privacyManifests: privacyManifest(TEAM_COLLECTED),
      infoPlist: {
        CFBundleDisplayName: '우집사 팀',
        ITSAppUsesNonExemptEncryption: false,
        NSAppTransportSecurity: { NSAllowsArbitraryLoads: false, NSAllowsLocalNetworking: allowsCleartext(env) },
      },
    },
    android: {
      package: id,
      versionCode: build,
      icon: './assets/icon.png',
      adaptiveIcon: { foregroundImage: './assets/android-icon-foreground.png', backgroundColor: '#27A2BD' },
      permissions: [],
      // No Auto Backup: it would copy the queued job photos (plain files) to the cloud and restore a job store whose
      // Keystore key never comes back.
      allowBackup: false,
    },
    locales: {
      ko: { ios: { CFBundleDisplayName: '우집사 팀' }, android: { app_name: '우집사 팀' } },
      en: { ios: { CFBundleDisplayName: 'Uzipsa Team' }, android: { app_name: 'Uzipsa Team' } },
    },
    plugins: [
      'expo-router',
      // M10.2 app lock: the session's PIN or Face ID / fingerprint unlock (secure-store item behind the OS prompt).
      ['expo-secure-store', { faceIDPermission: '앱 잠금을 Face ID로 풀려면 필요해요.' }],
      ['expo-local-authentication', { faceIDPermission: '앱 잠금을 Face ID로 풀려면 필요해요.' }],
      // The customer app's brand launch screen (wordmark on brand colour) from ./assets/splash-logo.png.
      '../customer/plugins/ios-splash',
      // The offline job store is encrypted (plan §6): SQLCipher, keyed from the Keychain / Keystore.
      ['expo-sqlite', { useSQLCipher: true }],
      // Job photos (M3.4): the camera and the photo library, no microphone.
      [
        'expo-image-picker',
        {
          cameraPermission: '작업 전후 사진을 찍어 사무실에 보내려면 카메라가 필요해요.',
          photosPermission: '찍어 둔 작업 사진을 골라 보내려면 사진 접근이 필요해요.',
          microphonePermission: false,
        },
      ],
      ['expo-build-properties', { android: { usesCleartextTraffic: allowsCleartext(env) } }],
    ],
    experiments: { typedRoutes: false },
    extra: { eas: { projectId: env.EAS_PROJECT_ID?.trim() || env.EAS_BUILD_PROJECT_ID } },
  };
}

export default buildConfig(process.env);

import type { ExpoConfig } from 'expo/config';

/**
 * Card and wallet apps the payment WebView may open (iOS `canOpenURL` list; the Flutter app's list without the social
 * sign-in schemes, which Version 1 does not use).
 */
export const PAY_APP_SCHEMES = [
  'ispmobile',
  'kftc-bankpay',
  'kakaotalk',
  'supertoss',
  'payco',
  'shinhan-sr-ansimclick',
  'smhyundaiansimclick',
  'hdcardappcardansimclick',
  'lottesmartpay',
  'lotteappcard',
  'mpocket.online.ios',
  'kb-acp',
  'nhappcardansimclick',
  'nonghyupcardansimclick',
  'hanawalletmembers',
  'cloudpay',
  'newsmartpib',
  'citimobileapp',
  'tauthlink',
  'ktauthexternalcall',
  'upluscorporation',
  'naversearchapp',
];

/** Play's ceiling for versionCode; build-number.py refuses anything above it too. */
const PLAY_MAX_VERSION_CODE = 2_100_000_000;

type Env = Record<string, string | undefined>;

const isStoreBuild = (env: Env) => env.EAS_BUILD_PROFILE === 'production';

/**
 * Android versionCode and iOS build number: whole minutes since 2026-01-01 from G:/Uzipsa scripts/ci/build-number.py,
 * passed by CI as BUILD_NUMBER, the same scheme the Flutter store builds used, so the update always installs (B1).
 * Never a counter. A store build without it fails here instead of shipping a number Play would reject.
 */
export function storeBuildNumber(env: Env): number | undefined {
  const raw = env.BUILD_NUMBER?.trim();
  if (!raw) {
    if (isStoreBuild(env))
      throw new Error('BUILD_NUMBER is not set: store builds take it from scripts/ci/build-number.py');
    return undefined;
  }
  const n = Number(raw);
  if (!/^\d+$/.test(raw) || n < 1 || n > PLAY_MAX_VERSION_CODE)
    throw new Error(`BUILD_NUMBER ${raw} is not a build number`);
  return n;
}

/**
 * OTA from the install's own server (D5 = A, update-path doc §8): the signed manifest ships with the signed release
 * and the server serves it at /v1/app-updates/manifest. The certificate is the install's public one (UPDATES_CERT,
 * a path relative to this folder, as expo-updates reads it); its private key stays a CI secret. Without a server address or certificate, updates are off (dev builds);
 * a store build must have both.
 */
export function updatesConfig(env: Env): ExpoConfig['updates'] {
  const base = env.EXPO_PUBLIC_API_BASE?.trim().replace(/\/+$/, '');
  const cert = env.UPDATES_CERT?.trim();
  if (!base || !cert) {
    if (isStoreBuild(env)) throw new Error('store builds need EXPO_PUBLIC_API_BASE and UPDATES_CERT for updates');
    return { enabled: false };
  }
  if (!/^https:\/\/[^/]+/.test(base) && isStoreBuild(env)) throw new Error('EXPO_PUBLIC_API_BASE must be https');
  if (/^([a-zA-Z]:)?[\\/]/.test(cert))
    throw new Error('UPDATES_CERT must be relative to apps/customer (copy it to certs/)');
  return {
    enabled: true,
    url: `${base}/v1/app-updates/manifest`,
    checkAutomatically: 'ON_LOAD',
    fallbackToCacheTimeout: 0,
    codeSigningCertificate: cert,
    codeSigningMetadata: { keyid: 'main', alg: 'rsa-v1_5-sha256' },
  };
}

/**
 * Firebase files of DODA's project: the same app the 1.6.x app used, so the FCM token survives the update. Not in git;
 * CI or an EAS file variable provides them. Prebuild fails when one is missing.
 */
const firebaseFile = (env: Env, name: string, fallback: string) => env[name]?.trim() || fallback;

/**
 * Plain http only for a non-store build whose server is plain http (a local server, emulator 10.0.2.2): Android release
 * builds refuse cleartext otherwise. Store builds are https-only.
 */
export const allowsCleartext = (env: Env) =>
  !isStoreBuild(env) && /^http:\/\//.test(env.EXPO_PUBLIC_API_BASE?.trim() ?? '');

// Per-install values (API domain, Firebase files, update certificate) come from the environment, never from code.
export function buildConfig(env: Env): ExpoConfig {
  const build = storeBuildNumber(env);
  return {
    name: '우집사',
    slug: 'uzipsa',
    // `uzipsapay` brings the customer back from ISP and app-card apps (Toss card.appScheme, src/paylinks.ts).
    scheme: ['uzipsa', 'uzipsapay'],
    version: '2.0.0',
    runtimeVersion: { policy: 'fingerprint' },
    updates: updatesConfig(env),
    orientation: 'portrait',
    userInterfaceStyle: 'light',
    ios: {
      bundleIdentifier: 'kr.co.uzipsa.customer',
      appleTeamId: '283BFNU8GR',
      buildNumber: build === undefined ? undefined : String(build),
      supportsTablet: false,
      googleServicesFile: firebaseFile(env, 'GOOGLE_SERVICE_INFO_PLIST', './firebase/GoogleService-Info.plist'),
      // No keychain-access-groups: the default group is where the 1.6.x app's sign-in lives (update-path doc §1).
      entitlements: { 'aps-environment': 'production' },
      infoPlist: {
        LSApplicationQueriesSchemes: PAY_APP_SCHEMES,
        UIBackgroundModes: ['remote-notification'],
        ITSAppUsesNonExemptEncryption: false,
      },
    },
    android: {
      package: 'kr.co.uzipsa.customer',
      versionCode: build,
      googleServicesFile: firebaseFile(env, 'GOOGLE_SERVICES_JSON', './firebase/google-services.json'),
      permissions: ['android.permission.POST_NOTIFICATIONS'],
    },
    web: {
      output: 'single',
      lang: 'ko', // Korean UI: screen readers pick a Korean voice
      bundler: 'metro',
    },
    locales: {
      ko: { CFBundleDisplayName: '우집사' },
      en: { CFBundleDisplayName: 'Uzipsa' },
    },
    plugins: [
      'expo-router',
      'expo-secure-store',
      [
        'expo-image-picker',
        {
          photosPermission: '상담 채팅과 후기에 사진을 올리려면 사진 보관함 접근이 필요해요.',
          cameraPermission: false,
          microphonePermission: false,
        },
      ],
      './plugins/pay-queries',
      '@react-native-firebase/app',
      '@react-native-firebase/messaging',
      // React Native Firebase 27 builds only as dynamic frameworks on iOS.
      [
        'expo-build-properties',
        { ios: { useFrameworks: 'dynamic' }, android: { usesCleartextTraffic: allowsCleartext(env) } },
      ],
    ],
    experiments: {
      typedRoutes: false,
      // The web build is served under /app/ (update-path §7.1); src/pay.tsx WEB_BASE must match.
      baseUrl: '/app',
    },
  };
}

export default buildConfig(process.env);

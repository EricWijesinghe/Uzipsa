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

const PHOTOS_KO = '상담 채팅과 후기에 사진을 올리려면 사진 보관함 접근이 필요해요.';

const collected = (type: string, linked = true) => ({
  NSPrivacyCollectedDataType: `NSPrivacyCollectedDataType${type}`,
  NSPrivacyCollectedDataTypeLinked: linked,
  NSPrivacyCollectedDataTypeTracking: false,
  NSPrivacyCollectedDataTypePurposes: ['NSPrivacyCollectedDataTypePurposeAppFunctionality'],
});

/**
 * PrivacyInfo.xcprivacy. Collected data: what the app sends to the install's own server for the service (sign-in
 * phone, name and address of the visit, payments through the Toss page, chat with photos, push token, error reports);
 * no tracking, no analytics, no advertising. App Store Connect's privacy answers must say the same. Required-reason
 * APIs: the ones React Native and Expo modules use (Expo's documented set).
 */
const PRIVACY_MANIFEST = {
  NSPrivacyTracking: false,
  NSPrivacyTrackingDomains: [],
  NSPrivacyCollectedDataTypes: [
    collected('Name'),
    collected('PhoneNumber'),
    collected('PhysicalAddress'),
    collected('PaymentInfo'),
    collected('PurchaseHistory'),
    collected('UserID'),
    collected('DeviceID'),
    collected('PhotosorVideos'),
    collected('OtherUserContent'),
    collected('CustomerSupport'),
    collected('CrashData', false),
  ],
  NSPrivacyAccessedAPITypes: [
    {
      NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategoryUserDefaults',
      NSPrivacyAccessedAPITypeReasons: ['CA92.1'],
    },
    {
      NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategoryFileTimestamp',
      NSPrivacyAccessedAPITypeReasons: ['0A2A.1', '3B52.1', 'C617.1'],
    },
    {
      NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategoryDiskSpace',
      NSPrivacyAccessedAPITypeReasons: ['E174.1', '85F4.1'],
    },
    {
      NSPrivacyAccessedAPIType: 'NSPrivacyAccessedAPICategorySystemBootTime',
      NSPrivacyAccessedAPITypeReasons: ['35F9.1'],
    },
  ],
};

/** Play's ceiling for versionCode; build-number.py refuses anything above it too. */
const PLAY_MAX_VERSION_CODE = 2_100_000_000;
/** build-number.py's EPOCH, 2026-01-01T00:00:00Z. */
const BUILD_EPOCH_MS = Date.UTC(2026, 0, 1);

type Env = Record<string, string | undefined>;

const isStoreBuild = (env: Env) => env.EAS_BUILD_PROFILE === 'production';

/**
 * Android versionCode and iOS build number: whole minutes since 2026-01-01, the scheme of Uzipsa
 * scripts/ci/build-number.py that the Flutter store builds used, so the update always installs (B1). Never a counter.
 * CI passes it as BUILD_NUMBER; an EAS cloud store build without it computes the same formula on the build server
 * (shell variables do not reach that machine).
 */
export function storeBuildNumber(env: Env, now = Date.now()): number | undefined {
  const raw =
    env.BUILD_NUMBER?.trim() || (isStoreBuild(env) ? String(Math.floor((now - BUILD_EPOCH_MS) / 60_000)) : '');
  if (!raw) return undefined;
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
    // ASCII: Xcode derives the project and binary name from it (Korean letters fall back to 'app', which collides with
    // the bundled app/ assets folder). The home-screen name stays 우집사 through CFBundleDisplayName and the locales.
    name: 'Uzipsa',
    slug: 'uzipsa',
    // `uzipsapay` brings the customer back from ISP and app-card apps (Toss card.appScheme, src/paylinks.ts).
    scheme: ['uzipsa', 'uzipsapay'],
    version: '3.2.0',
    runtimeVersion: { policy: 'fingerprint' },
    updates: updatesConfig(env),
    orientation: 'portrait',
    userInterfaceStyle: 'light',
    ios: {
      bundleIdentifier: 'kr.co.uzipsa.customer',
      appleTeamId: '283BFNU8GR',
      buildNumber: build === undefined ? undefined : String(build),
      deploymentTarget: '16.4',
      icon: './assets/icon.png', // 1024 px, no alpha (App Store rule)
      supportsTablet: false,
      privacyManifests: PRIVACY_MANIFEST,
      googleServicesFile: firebaseFile(env, 'GOOGLE_SERVICE_INFO_PLIST', './firebase/GoogleService-Info.plist'),
      // No keychain-access-groups: the default group is where the 1.6.x app's sign-in lives (update-path doc §1).
      entitlements: { 'aps-environment': 'production' },
      infoPlist: {
        CFBundleDisplayName: '우집사',
        LSApplicationQueriesSchemes: PAY_APP_SCHEMES,
        UIBackgroundModes: ['remote-notification'],
        ITSAppUsesNonExemptEncryption: false,
        // HTTPS only; plain http to the local network only for a development build pointed at an http server.
        NSAppTransportSecurity: { NSAllowsArbitraryLoads: false, NSAllowsLocalNetworking: allowsCleartext(env) },
      },
    },
    android: {
      package: 'kr.co.uzipsa.customer',
      versionCode: build,
      icon: './assets/icon.png',
      // The white wordmark inside the 66 dp safe zone on the middle colour of the icon's blue gradient (#4A9BFF to #1F4FD1).
      adaptiveIcon: { foregroundImage: './assets/android-icon-foreground.png', backgroundColor: '#3575E8' },
      googleServicesFile: firebaseFile(env, 'GOOGLE_SERVICES_JSON', './firebase/google-services.json'),
      permissions: ['android.permission.POST_NOTIFICATIONS'],
    },
    web: {
      output: 'single',
      lang: 'ko', // Korean UI: screen readers pick a Korean voice
      bundler: 'metro',
    },
    // Per platform: flat keys would also become Android string resources, and Android release lint refuses
    // translations of keys the default strings.xml lacks (CFBundleDisplayName).
    locales: {
      ko: {
        ios: { CFBundleDisplayName: '우집사', NSPhotoLibraryUsageDescription: PHOTOS_KO },
        android: { app_name: '우집사' },
      },
      en: {
        ios: {
          CFBundleDisplayName: 'Uzipsa',
          NSPhotoLibraryUsageDescription:
            'Photo library access lets you add photos to your consultation chat and reviews.',
        },
        android: { app_name: 'Uzipsa' },
      },
    },
    plugins: [
      'expo-router',
      ['expo-secure-store', { faceIDPermission: false }], // no biometric-locked items: no Face ID prompt text
      [
        'expo-image-picker',
        {
          photosPermission: PHOTOS_KO,
          cameraPermission: false,
          microphonePermission: false,
        },
      ],
      './plugins/pay-queries',
      './plugins/ios-splash',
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
    // `eas init` cannot write into a code config: the id comes from EAS_PROJECT_ID on the owner's machine and from
    // EAS_BUILD_PROJECT_ID, which EAS sets on its build servers.
    extra: { eas: { projectId: env.EAS_PROJECT_ID?.trim() || env.EAS_BUILD_PROJECT_ID } },
  };
}

export default buildConfig(process.env);

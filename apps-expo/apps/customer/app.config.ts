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

// Per-install values (API domain) come from the environment at build time, never from code.
const config: ExpoConfig = {
  name: '우집사',
  slug: 'uzipsa',
  // `uzipsapay` brings the customer back from ISP and app-card apps (Toss card.appScheme, src/paylinks.ts).
  scheme: ['uzipsa', 'uzipsapay'],
  version: '2.0.0',
  orientation: 'portrait',
  userInterfaceStyle: 'light',
  ios: {
    bundleIdentifier: 'kr.co.uzipsa.customer',
    appleTeamId: '283BFNU8GR',
    supportsTablet: false,
    infoPlist: { LSApplicationQueriesSchemes: PAY_APP_SCHEMES },
  },
  android: {
    package: 'kr.co.uzipsa.customer',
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
  ],
  experiments: {
    typedRoutes: false,
  },
};

export default config;

import type { ExpoConfig } from 'expo/config';

// Per-install values (API domain) come from the environment at build time, never from code.
const config: ExpoConfig = {
  name: '우집사',
  slug: 'uzipsa',
  scheme: 'uzipsa',
  version: '2.0.0',
  orientation: 'portrait',
  userInterfaceStyle: 'light',
  ios: {
    bundleIdentifier: 'kr.co.uzipsa.customer',
    appleTeamId: '283BFNU8GR',
    supportsTablet: false,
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
  plugins: ['expo-router', 'expo-secure-store'],
  experiments: {
    typedRoutes: false,
  },
};

export default config;

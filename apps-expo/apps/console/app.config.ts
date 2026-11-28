import type { ExpoConfig } from 'expo/config';

// Web only in Version 1: served by the API server under /admin/, same origin as the API.
const config: ExpoConfig = {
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

export default config;

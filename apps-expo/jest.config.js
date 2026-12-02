/** One Jest run for every workspace: packages and both apps. */
module.exports = {
  preset: 'jest-expo',
  roots: ['<rootDir>/packages', '<rootDir>/apps'],
  testMatch: ['**/test/**/*.test.ts?(x)'],
  setupFilesAfterEnv: ['<rootDir>/jest.setup.js'],
  testPathIgnorePatterns: ['/node_modules/', '/dist/', '/dist-dev/'],
  // jest-expo's list, plus the ICU message formatter, which ships ES modules only.
  transformIgnorePatterns: [
    '/node_modules/(?!(.pnpm|react-native|@react-native|@react-native-community|expo|@expo|@expo-google-fonts|react-navigation|@react-navigation|@sentry/react-native|native-base|standard-navigation|intl-messageformat|@formatjs))',
    '/node_modules/react-native-reanimated/plugin/',
    '/node_modules/@react-native/babel-preset/',
  ],
  collectCoverageFrom: [
    'packages/*/src/**/*.{ts,tsx}',
    'apps/*/app/**/*.{ts,tsx}',
    'apps/*/src/**/*.{ts,tsx}',
    '!packages/*/src/gen/**',
    '!packages/*/src/icons.ts',
    // Platform entry points: native storage and the root layouts are exercised by the native smoke run, not jest.
    '!packages/api/src/storage.ts',
    // The phone biometric prompt (M10.2): its logic is tested through AppLock with a fake.
    '!packages/api/src/biometrics.ts',
    // The team app's SQLCipher store and photo folder are native-only (their logic is tested through the Sql seam).
    '!packages/offline/src/secure-db.ts',
    '!packages/offline/src/files.ts',
    '!apps/*/app/_layout.tsx',
  ],
  // The plan's floor, over packages and apps alike.
  coverageThreshold: { global: { statements: 80, branches: 80, functions: 80, lines: 80 } },
};

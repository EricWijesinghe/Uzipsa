const { defineConfig } = require('eslint/config');
const expoConfig = require('eslint-config-expo/flat');

module.exports = defineConfig([
  expoConfig,
  {
    ignores: [
      '**/dist/**',
      '**/dist-dev/**',
      '**/.expo/**',
      '**/node_modules/**',
      'packages/api/src/gen/**',
      'coverage/**',
    ],
  },
  {
    rules: {
      'no-console': 'error',
      'react-hooks/exhaustive-deps': 'error',
    },
  },
  { files: ['**/*.ts', '**/*.tsx'], rules: { '@typescript-eslint/no-explicit-any': 'error' } },
  {
    // Shared packages never reach into an app.
    files: ['packages/**'],
    rules: { 'no-restricted-imports': ['error', { patterns: ['@uzipsa/customer', '@uzipsa/console', '**/apps/**'] }] },
  },
  { files: ['scripts/**', '*.config.js'], rules: { 'no-console': 'off' } },
]);

import js from '@eslint/js';
import { recommended as eslintComments } from '@eslint-community/eslint-plugin-eslint-comments/configs';
import eslintReact from '@eslint-react/eslint-plugin';
import vitest from '@vitest/eslint-plugin';
import { defineConfig, globalIgnores } from 'eslint/config';
import prettier from 'eslint-config-prettier/flat';
import { createTypeScriptImportResolver } from 'eslint-import-resolver-typescript';
import { flatConfigs as importX } from 'eslint-plugin-import-x';
import jsxA11y from 'eslint-plugin-jsx-a11y';
import reactHooks from 'eslint-plugin-react-hooks';
import { reactRefresh } from 'eslint-plugin-react-refresh';
import globals from 'globals';
import { configs as typescript } from 'typescript-eslint';

// 화면(React)이 도는 곳. 여기서는 node · electron 을 부를 수 없다.
const BROWSER_FILES = ['apps/desktop/src/renderer/**/*.{ts,tsx}', 'packages/*/src/**/*.{ts,tsx}'];
const TEST_FILES = ['**/*.test.{ts,tsx}'];
// 테스트만 쓰는 준비 코드. 테스트 도구를 가져와도 된다.
const TEST_SUPPORT_FILES = ['**/test-setup.ts'];
// 도구가 기본 내보내기를 요구하는 설정 파일.
const CONFIG_FILES = ['*.config.{js,ts}', '**/*.config.{js,ts}', '**/vitest.config.*.ts'];

export default defineConfig(
  // scripts/: the owner's signing tool, plain Node outside the TypeScript projects.
  globalIgnores(['**/node_modules/', '**/dist/', '**/out/', '**/coverage/', 'scripts/']),

  {
    // 쓰이지 않는 eslint-disable 은 지운다 — 규칙을 끈 자리가 조용히 남지 않게.
    linterOptions: {
      reportUnusedDisableDirectives: 'error',
      reportUnusedInlineConfigs: 'error',
    },
  },

  js.configs.recommended,
  typescript.strictTypeChecked,
  typescript.stylisticTypeChecked,
  importX.recommended,
  importX.typescript,
  eslintComments,

  {
    languageOptions: {
      parserOptions: {
        projectService: true,
        tsconfigRootDir: import.meta.dirname,
      },
    },
    settings: {
      'import-x/resolver-next': [
        createTypeScriptImportResolver({
          project: ['tsconfig.json', 'apps/*/tsconfig.*.json', 'packages/*/tsconfig.json'],
          noWarnOnMultipleProjects: true,
        }),
      ],
    },
    rules: {
      // ── 실수를 막는 것 ──
      eqeqeq: ['error', 'always'],
      curly: ['error', 'all'],
      'no-console': 'error',
      'no-alert': 'error',
      'no-eval': 'error',
      'no-new-func': 'error',
      'no-script-url': 'error',
      'no-param-reassign': 'error',
      'no-return-assign': ['error', 'always'],
      'no-sequences': 'error',
      'no-self-compare': 'error',
      'no-template-curly-in-string': 'error',
      'no-unmodified-loop-condition': 'error',
      'no-unreachable-loop': 'error',
      'no-promise-executor-return': 'error',
      'no-await-in-loop': 'error',
      'no-implicit-coercion': 'error',
      'array-callback-return': ['error', { checkForEach: true }],
      'default-case-last': 'error',
      'guard-for-in': 'error',
      radix: 'error',

      // ── 읽기 쉽게 ──
      'no-nested-ternary': 'error',
      'no-unneeded-ternary': 'error',
      'no-else-return': ['error', { allowElseIf: false }],
      'no-lonely-if': 'error',
      'no-useless-rename': 'error',
      'no-useless-return': 'error',
      'object-shorthand': 'error',
      'prefer-template': 'error',
      'prefer-object-has-own': 'error',
      'sort-imports': ['error', { ignoreDeclarationSort: true, ignoreCase: true }],

      // ── 크기 한도: 넘으면 쪼갠다 ──
      complexity: ['error', 15],
      'max-depth': ['error', 3],
      'max-params': ['error', 4],
      'max-lines': ['error', { max: 300, skipBlankLines: true, skipComments: true }],

      // ── 타입 ──
      '@typescript-eslint/consistent-type-imports': [
        'error',
        { prefer: 'type-imports', fixStyle: 'separate-type-imports' },
      ],
      '@typescript-eslint/consistent-type-exports': 'error',
      '@typescript-eslint/no-import-type-side-effects': 'error',
      // 객체를 `as` 로 덮어씌워 빠진 속성을 숨기지 못하게 한다.
      '@typescript-eslint/consistent-type-assertions': [
        'error',
        { assertionStyle: 'as', objectLiteralTypeAssertions: 'never' },
      ],
      '@typescript-eslint/explicit-module-boundary-types': 'error',
      // 인터페이스의 메서드를 속성으로 적어야 매개변수 타입이 엄격하게 검사된다.
      '@typescript-eslint/method-signature-style': ['error', 'property'],
      '@typescript-eslint/switch-exhaustiveness-check': [
        'error',
        { requireDefaultForNonUnion: true, considerDefaultExhaustiveForUnions: false },
      ],
      // 조건에는 불리언만 쓴다 — 0 이나 빈 글자가 거짓으로 새는 것을 막는다(화면에 0 이 찍히는 실수).
      '@typescript-eslint/strict-boolean-expressions': [
        'error',
        {
          allowString: false,
          allowNumber: false,
          allowNullableObject: false,
          allowNullableBoolean: false,
          allowNullableString: false,
          allowNullableNumber: false,
          allowAny: false,
        },
      ],
      // 숫자는 글자 틀에 그대로 넣어도 된다(`${count}건`). 그 밖의 타입은 글자로 바꿔서 넣는다.
      '@typescript-eslint/restrict-template-expressions': ['error', { allowNumber: true }],
      '@typescript-eslint/no-shadow': 'error',
      '@typescript-eslint/default-param-last': 'error',
      '@typescript-eslint/prefer-readonly': 'error',
      '@typescript-eslint/promise-function-async': 'error',
      '@typescript-eslint/require-array-sort-compare': 'error',
      '@typescript-eslint/no-unnecessary-qualifier': 'error',
      '@typescript-eslint/no-useless-empty-export': 'error',
      '@typescript-eslint/no-loop-func': 'error',
      '@typescript-eslint/naming-convention': [
        'error',
        { selector: 'default', format: ['camelCase'], leadingUnderscore: 'forbid' },
        { selector: 'import', format: ['camelCase', 'PascalCase'] },
        // 쓰지 않는 매개변수는 밑줄로 시작해 표시한다(콜백의 앞자리 인자).
        { selector: 'parameter', format: ['camelCase'], leadingUnderscore: 'allow' },
        { selector: 'variable', format: ['camelCase', 'PascalCase', 'UPPER_CASE'] },
        { selector: 'function', format: ['camelCase', 'PascalCase'] },
        { selector: 'typeLike', format: ['PascalCase'] },
        // 서버 · 도구가 정한 이름(헤더, 규칙 이름 등)은 따옴표로 적은 것만 그대로 둔다.
        { selector: 'objectLiteralProperty', modifiers: ['requiresQuotes'], format: null },
        {
          selector: 'objectLiteralProperty',
          format: ['camelCase', 'PascalCase', 'UPPER_CASE'],
        },
      ],

      // ── import ──
      'import-x/no-cycle': 'error',
      'import-x/no-self-import': 'error',
      'import-x/no-useless-path-segments': 'error',
      'import-x/no-relative-packages': 'error',
      'import-x/no-mutable-exports': 'error',
      'import-x/no-default-export': 'error',
      'import-x/no-extraneous-dependencies': [
        'error',
        {
          devDependencies: [...TEST_FILES, ...TEST_SUPPORT_FILES, ...CONFIG_FILES],
          optionalDependencies: false,
        },
      ],
      'import-x/first': 'error',
      'import-x/newline-after-import': 'error',
      'import-x/no-duplicates': 'error',
      'import-x/order': [
        'error',
        {
          groups: ['builtin', 'external', 'internal', 'parent', 'sibling', 'index', 'type'],
          'newlines-between': 'always',
          alphabetize: { order: 'asc' },
        },
      ],

      // ── 규칙을 끌 때 ──
      // 이유를 적지 않은 eslint-disable 은 받지 않는다.
      '@eslint-community/eslint-comments/require-description': 'error',
    },
  },

  {
    files: BROWSER_FILES,
    extends: [
      eslintReact.configs['strict-type-checked'],
      reactHooks.configs.flat['recommended-latest'],
      reactRefresh.configs.vite(),
      jsxA11y.flatConfigs.strict,
    ],
    languageOptions: { globals: globals.browser },
    rules: {
      'import-x/no-nodejs-modules': 'error',
      'no-restricted-imports': [
        'error',
        {
          paths: [{ name: 'electron', message: '화면은 window.desktop 으로만 창 밖 기능을 쓴다.' }],
          patterns: [
            {
              group: ['**/main/**', '**/preload/**'],
              message:
                '화면에서 main · preload 코드를 가져오지 않는다. 함께 쓰는 것은 shared 에 둔다.',
            },
          ],
        },
      ],
    },
  },

  {
    files: ['apps/desktop/src/{main,preload}/**/*.ts'],
    // electron 은 실행할 때 Electron 이 넣어 주는 모듈이라 dependencies 에 적지 않는다.
    extends: [importX.electron],
    languageOptions: { globals: globals.node },
    rules: {
      'no-restricted-imports': [
        'error',
        {
          patterns: [
            {
              group: ['**/renderer/**'],
              message:
                'main · preload 에서 화면 코드를 가져오지 않는다. 함께 쓰는 것은 shared 에 둔다.',
            },
          ],
        },
      ],
    },
  },

  {
    files: TEST_FILES,
    extends: [vitest.configs.recommended],
    rules: {
      // .only · .skip 이 남으면 돌지 않은 테스트가 통과로 보인다.
      'vitest/no-focused-tests': 'error',
      'vitest/no-disabled-tests': 'error',
      'vitest/no-conditional-expect': 'error',
      'vitest/no-conditional-in-test': 'error',
      'vitest/no-standalone-expect': 'error',
      'vitest/consistent-test-it': ['error', { fn: 'it' }],
      'vitest/prefer-strict-equal': 'error',
      'vitest/require-top-level-describe': 'error',
      'react-refresh/only-export-components': 'off',
    },
  },

  {
    files: CONFIG_FILES,
    languageOptions: { globals: globals.node },
    rules: {
      'import-x/no-default-export': 'off',
      'import-x/no-nodejs-modules': 'off',
      // 플러그인이 정한 규칙 · 설정 이름을 그대로 적는다.
      '@typescript-eslint/naming-convention': 'off',
    },
  },

  // 모양은 Prettier 가 맡는다. 맨 끝에 둬서 겹치는 규칙을 끈다.
  prettier,
);

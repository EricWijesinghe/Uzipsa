const { jest } = require('@jest/globals');

// Screen tests query the copy as written; the word joiners Txt adds on native are covered by the ui unit test.
jest.mock('./packages/ui/src/keep-all', () => ({ keepAll: (s) => s }));

import { afterEach, describe, expect, it, jest } from '@jest/globals';
import { Platform } from 'react-native';

import { secureKeyStore } from '@uzipsa/api';
import { i18next, initI18n } from '@uzipsa/i18n';

import { restoreConsoleLang, setConsoleLang, startLang } from '../src/brand';

initI18n('ko');

describe('console language', () => {
  const page = globalThis as { localStorage?: Pick<Storage, 'getItem' | 'setItem'> };
  afterEach(async () => {
    delete page.localStorage;
    jest.restoreAllMocks();
    await i18next.changeLanguage('ko');
  });

  it('opens in Korean on an English browser until the user picks English', () => {
    const data: Record<string, string> = {};
    page.localStorage = { getItem: (k) => data[k] ?? null, setItem: (k, v) => void (data[k] = v) };
    jest.replaceProperty(globalThis, 'navigator', { language: 'en-US' } as Navigator);
    expect(startLang()).toBe('ko');
    jest.replaceProperty(Platform, 'OS', 'web');
    setConsoleLang('en');
    expect(i18next.language).toBe('en');
    expect(startLang()).toBe('en');
  });

  it('reads the phone choice back from SecureStore at start', async () => {
    jest.spyOn(secureKeyStore, 'get').mockResolvedValue('en');
    await restoreConsoleLang();
    expect(i18next.language).toBe('en');
  });
});

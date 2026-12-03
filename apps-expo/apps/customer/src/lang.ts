import { secureKeyStore, type KeyStore } from '@uzipsa/api';
import { restoreLang, switchLang, type Lang } from '@uzipsa/i18n';

/** 'en' once the customer picked English in 더보기; the app opens in Korean otherwise. */
export const LANG_KEY = 'customer.lang';
let store: KeyStore = secureKeyStore;

/** Tests put a memory store here. */
export function setLangStore(next: KeyStore) {
  store = next;
}

export const restoreCustomerLang = () => restoreLang(store, LANG_KEY);
export const setCustomerLang = (lang: Lang) => switchLang(store, LANG_KEY, lang);

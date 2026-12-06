// Before i18next-icu formats anything: Hermes on phones has no Intl.PluralRules.
import './plural-rules';
import { createInstance, type i18n as I18n } from 'i18next';
import { createContext, createElement, useContext, type ReactNode } from 'react';
import ICU from 'i18next-icu';
import { initReactI18next, useTranslation } from 'react-i18next';

import en from './locales/en.json';
import ko from './locales/ko.json';

export type Lang = 'ko' | 'en';
/** Every message key; generated from the ARB files by scripts/arb-to-json.mjs. */
export type MessageKey = keyof typeof ko;

/** One instance for the app; `initI18n` configures it once. */
export const i18next: I18n = createInstance();

/** Korean first: the app opens in Korean unless the user picked English. */
export function initI18n(lng: Lang = 'ko'): I18n {
  if (!i18next.isInitialized) {
    void i18next
      .use(ICU)
      .use(initReactI18next)
      .init({
        lng,
        fallbackLng: 'ko',
        resources: { ko: { translation: ko }, en: { translation: en } },
        // ARB keys are flat and may contain dots or colons in future copies.
        keySeparator: false,
        nsSeparator: false,
        interpolation: { escapeValue: false },
        returnNull: false,
        initAsync: false,
      });
  }
  return i18next;
}

type Params = Record<string, string | number>;
export type T = (key: MessageKey, params?: Params) => string;

/** The user's stored choice, else Korean: every app opens in Korean whatever the phone or browser language is. */
export function pickLang(stored: string | null | undefined): Lang {
  return stored === 'en' ? 'en' : 'ko';
}

/** Each language named in itself, so either reader finds the way back. */
export const LANG_NAMES: Record<Lang, string> = { ko: '한국어', en: 'English' };

/** Where an app keeps the choice: the KeyStore shape of @uzipsa/api (SecureStore on phones, localStorage on web). */
type LangStore = { get(key: string): Promise<string | null>; set(key: string, value: string): Promise<void> };

/** Applies the stored choice; nothing stored or unreadable storage keeps Korean. */
export async function restoreLang(store: LangStore, key: string): Promise<Lang> {
  const lang = pickLang(await store.get(key).catch(() => null));
  if (i18next.language !== lang) await i18next.changeLanguage(lang);
  return lang;
}

/** Switches every screen now and remembers it; a failed write still switches until the app restarts. */
export async function switchLang(store: LangStore, key: string, lang: Lang): Promise<void> {
  await i18next.changeLanguage(lang);
  await store.set(key, lang).catch(() => undefined);
}

const BrandNameContext = createContext<Record<Lang, string>>({ ko: '', en: '' });

/** The business name from GET /v1/brand (`name`, `name_en`); an empty value keeps the fallback name. */
export function BrandNameProvider({
  ko,
  en,
  children,
}: {
  ko?: string | null;
  en?: string | null;
  children: ReactNode;
}) {
  return createElement(BrandNameContext.Provider, { value: { ko: ko ?? '', en: en ?? '' } }, children);
}

const HANGUL = /[\uac00-\ud7a3]/;

/**
 * The name for `lang`. English without an English name borrows the Korean one only when it is not Hangul, so an
 * English sentence never reads "우집사 News" (the fallback name stands in).
 */
export function brandName(named: Record<Lang, string>, lang: Lang): string {
  const own = named[lang].trim();
  if (own) return own;
  const ko = named.ko.trim();
  return ko && (lang === 'ko' || !HANGUL.test(ko)) ? ko : FALLBACK_BRAND[lang];
}

/** A server text for `lang`: Korean-only copy (support hours) is empty in English, so the caller's English stands in. */
export const textFor = (value: string, lang: Lang): string => (lang === 'en' && HANGUL.test(value) ? '' : value);

/** Typed translate function plus the label helpers that depend on server codes. */
export function useT() {
  const { t, i18n } = useTranslation();
  const named = useContext(BrandNameContext);
  const lang: Lang = i18n.language === 'en' ? 'en' : 'ko';
  const tt: T = (key, params) => (params ? t(key, params) : t(key));
  const brand = brandName(named, lang);
  return { t: tt, lang, ...labels(tt, lang), brand };
}

/** Labels built from server codes. An unknown code shows the code (services) or nothing (descriptions), never a key. */
export function labels(t: T, lang: Lang) {
  const has = (key: string): key is MessageKey => key in ko;
  const maybe = (key: string, fallback: string) => (has(key) ? t(key) : fallback);
  return {
    brand: FALLBACK_BRAND[lang],
    service: (code: string) => maybe(`svc_${code}`, code),
    serviceDesc: (code: string) => maybe(`svcDesc_${code}`, ''),
    serviceNotes: (code: string) =>
      maybe(`svcNotes_${code}`, '')
        .split('\n')
        .filter((l) => l.trim() !== ''),
    unitTitle: (code: string) => maybe(`unitTitle_${code}`, t('unitTitle_sofa')),
    unit: (key: string) => {
      if (key.startsWith('count_')) return t('unit_count', { n: key.slice(6) });
      const alias: Record<string, string> = { small: 'window_small', large: 'window_large' };
      return maybe(`unit_${alias[key] ?? key}`, key);
    },
    duration: (minutes: number) => {
      const h = Math.floor(minutes / 60);
      const m = minutes % 60;
      if (h === 0) return t('durM', { m });
      return m === 0 ? t('durH', { h }) : t('durHM', { h, m });
    },
    won: (amount: number) => formatWon(amount, lang),
    /** Calendar heading: 2026년 11월, November 2026 (a number pair like 11/2026 reads as a fraction). */
    monthTitle: (year: number, month: number) =>
      lang === 'en'
        ? new Date(Date.UTC(year, month - 1, 1)).toLocaleDateString('en-US', {
            month: 'long',
            year: 'numeric',
            timeZone: 'UTC',
          })
        : t('calMonth', { year, month }),
    /**
     * Sentence of a chat system message `{code, params}`. A code this build does not know (a newer server) reads as a
     * generic notice, never the raw code.
     */
    system: (code: string, params: Record<string, unknown> = {}) => {
      const num = (v: unknown) => (typeof v === 'number' ? v : 0);
      if (code === 'deposit_paid') return t('sys_deposit_paid', { amount: formatWon(num(params.amount), lang) });
      if (code === 'balance_due' || code === 'balance_paid')
        return t(`sys_${code}`, { amount: formatWon(num(params.amount), lang) });
      if (code === 'status_changed') {
        const s = num(params.status);
        // A cancel reads as the plain 2-5 sentence (c14, c24), not "status changed to 취소".
        if (s < 0) return t('sys_booking_cancelled');
        const key = s < 0 ? 'v1StCancelled' : s === 0 ? 'v1StConsult' : s >= 3 ? 'v1StDone' : 'v1StPaid';
        return t('sys_status_changed', { status: t(key) });
      }
      if (code === 'rescheduled') return t('sys_rescheduled', { date: String(params.visit_date ?? '') });
      const key = `sys_${code}`;
      if (!has(key)) return t('sysUnknown');
      const flat = Object.fromEntries(
        Object.entries(params).map(([k, v]) => [k, typeof v === 'number' ? v : String(v)]),
      );
      return t(key, flat);
    },
    /** Message for a failed call: `err_<code>` when the copy has one, else a network or generic line. */
    error: (e: unknown) => {
      const code = typeof e === 'object' && e !== null ? (e as { code?: unknown }).code : undefined;
      if (code === 'network' || code === 'timeout') return t('errorNetwork');
      return typeof code === 'string' ? maybe(`err_${code}`, t('errorGeneric')) : t('errorGeneric');
    },
  };
}

/** Business name until GET /v1/brand answers (BrandNameProvider). */
export const FALLBACK_BRAND: Record<Lang, string> = { ko: '우집사', en: 'Uzipsa' };

/** 45,000원 in Korean, ₩45,000 in English. */
export function formatWon(amount: number, lang: Lang): string {
  const n = new Intl.NumberFormat(lang === 'ko' ? 'ko-KR' : 'en-US').format(amount);
  return lang === 'ko' ? `${n}원` : `₩${n}`;
}

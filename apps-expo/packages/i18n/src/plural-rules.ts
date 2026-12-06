// Hermes (the iOS and Android engine) has no Intl.PluralRules. Without it intl-messageformat throws on every
// `{n, plural, ...}` message and i18next-icu prints the raw ICU text on screen. This fills the gap before any message is
// formatted. Web and Node keep their own Intl.PluralRules.
// shortcut: CLDR rules for Korean and English only (the Lang type); switch to @formatjs/intl-pluralrules for a third language.

type PluralType = 'cardinal' | 'ordinal';
type Category = 'one' | 'two' | 'few' | 'other';

const CATEGORIES: Record<'ko' | 'en', Record<PluralType, Category[]>> = {
  ko: { cardinal: ['other'], ordinal: ['other'] },
  en: { cardinal: ['one', 'other'], ordinal: ['one', 'two', 'few', 'other'] },
};

const langOf = (locales?: string | readonly string[]): 'ko' | 'en' => {
  const first = typeof locales === 'string' ? locales : locales?.[0];
  return first?.toLowerCase().startsWith('en') ? 'en' : 'ko';
};

/** English CLDR: cardinal "one" is exactly 1; ordinal 1st 2nd 3rd, but 11th 12th 13th. Korean has one form. */
export function pluralCategory(lang: 'ko' | 'en', value: number, type: PluralType = 'cardinal'): Category {
  const n = Math.abs(value);
  if (lang === 'ko' || !Number.isFinite(n)) return 'other';
  if (type === 'cardinal') return n === 1 ? 'one' : 'other';
  if (!Number.isInteger(n)) return 'other';
  const [m10, m100] = [n % 10, n % 100];
  if (m10 === 1 && m100 !== 11) return 'one';
  if (m10 === 2 && m100 !== 12) return 'two';
  if (m10 === 3 && m100 !== 13) return 'few';
  return 'other';
}

/** The part of Intl.PluralRules that i18next and intl-messageformat call. */
export class PluralRulesLite {
  private readonly lang: 'ko' | 'en';
  private readonly type: PluralType;

  constructor(locales?: string | readonly string[], options?: { type?: PluralType }) {
    this.lang = langOf(locales);
    this.type = options?.type === 'ordinal' ? 'ordinal' : 'cardinal';
  }

  static supportedLocalesOf(locales?: string | readonly string[]): string[] {
    const list = typeof locales === 'string' ? [locales] : [...(locales ?? [])];
    return list.filter((l) => /^(ko|en)\b/i.test(l));
  }

  select(value: number | string): Category {
    return pluralCategory(this.lang, Number(value), this.type);
  }

  resolvedOptions() {
    return { locale: this.lang, type: this.type, pluralCategories: [...CATEGORIES[this.lang][this.type]] };
  }
}

/** Installs PluralRulesLite where the engine has no Intl.PluralRules; returns whether it did. */
export function installPluralRules(intl: object | undefined = typeof Intl === 'undefined' ? undefined : Intl): boolean {
  if (!intl || typeof (intl as { PluralRules?: unknown }).PluralRules === 'function') return false;
  Object.defineProperty(intl, 'PluralRules', { value: PluralRulesLite, configurable: true, writable: true });
  return true;
}

installPluralRules();

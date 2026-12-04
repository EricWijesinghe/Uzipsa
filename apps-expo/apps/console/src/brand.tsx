// The business's own name, logo and colour (GET /v1/brand) and the console language, for every screen.

import { useQuery } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useEffect, type ReactNode } from 'react';
import { Platform } from 'react-native';

import { getBrand, secureKeyStore, useApi } from '@uzipsa/api';
import { BrandNameProvider, i18next, pickLang, restoreLang, switchLang, useT, type Lang } from '@uzipsa/i18n';
import { FillProvider, Icon, ownerFill } from '@uzipsa/ui';

import { adminKey } from './kit';

type Brand = {
  name?: unknown;
  name_en?: unknown;
  short_name?: unknown;
  logo_url?: unknown;
  primary_color?: unknown;
  fill_color?: unknown;
};

const text = (v: unknown) => (typeof v === 'string' && v.trim() !== '' ? v.trim() : null);

/** Under the admin key: saving 설정 refetches it like every other console query. */
export function useBrandInfo() {
  const api = useApi();
  return useQuery({ queryKey: adminKey('brand'), queryFn: () => getBrand(api) as Promise<Brand>, staleTime: 60_000 });
}

/** Brand name (never translated) and button colour from /v1/brand; the tab title follows the language. */
export function ConsoleBrand({ children }: { children: ReactNode }) {
  const brand = useBrandInfo().data;
  return (
    <BrandNameProvider ko={text(brand?.name)} en={text(brand?.name_en)}>
      <FillProvider fill={ownerFill(brand)}>
        <DocumentTitle />
        {children}
      </FillProvider>
    </BrandNameProvider>
  );
}

function DocumentTitle() {
  const { t, brand, lang } = useT();
  const title = t('consoleName', { brand });
  useEffect(() => {
    if (Platform.OS !== 'web' || typeof document === 'undefined') return;
    document.title = title;
    document.documentElement.lang = lang;
  }, [title, lang]);
  return null;
}

/** The owner's logo, else the house piece of the icon set. */
export function BrandMark({ size }: { size: number }) {
  const logo = text(useBrandInfo().data?.logo_url);
  if (!logo) return <Icon id="svc_whole_home" size={size} />;
  return (
    <Image source={{ uri: logo }} style={{ width: size, height: size, borderRadius: size / 4 }} contentFit="contain" />
  );
}

// ---- language ----

const LANG_KEY = 'uzipsa.console.lang';

function stored(): string | null {
  try {
    return typeof localStorage === 'undefined' ? null : localStorage.getItem(LANG_KEY);
  } catch {
    return null; // blocked storage: Korean
  }
}

/** The browser's stored choice, else Korean (whatever the browser language). Phones start Korean, then restoreConsoleLang. */
export function startLang(): Lang {
  return pickLang(stored());
}

/** Phones have no localStorage: the choice lives in SecureStore and is applied once at start. */
export function restoreConsoleLang(): Promise<unknown> {
  return Platform.OS === 'web' ? Promise.resolve() : restoreLang(secureKeyStore, LANG_KEY);
}

export function setConsoleLang(lang: Lang) {
  if (Platform.OS !== 'web') {
    void switchLang(secureKeyStore, LANG_KEY, lang);
    return;
  }
  try {
    localStorage.setItem(LANG_KEY, lang);
  } catch {
    // not remembered in a blocked-storage window; the switch still applies now
  }
  void i18next.changeLanguage(lang);
}

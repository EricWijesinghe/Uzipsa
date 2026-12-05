import { withJosa } from '../format/josa';

import { EN } from './en';

import type { Josa } from '../format/josa';

// 화면 말은 한국어가 먼저다. 운영체제 언어와 상관없이 한국어로 뜨고, 설정에서 고를 때만 영어로 바뀐다.
export type Lang = 'ko' | 'en';

const STORAGE_KEY = 'desk.language';
const listeners = new Set<() => void>();

// main 프로세스에서도 돈다(알림 영역 메뉴). 화면에만 있는 것은 있을 때만 쓴다.
interface StorageEventLike {
  readonly key: string | null;
}
interface ScreenHost {
  readonly document: { readonly documentElement: { lang: string } };
  addEventListener: (type: 'storage', listener: (event: StorageEventLike) => void) => void;
  removeEventListener: (type: 'storage', listener: (event: StorageEventLike) => void) => void;
}
const host = (globalThis as { window?: ScreenHost }).window;

function readStored(): Lang {
  try {
    return globalThis.localStorage.getItem(STORAGE_KEY) === 'en' ? 'en' : 'ko';
  } catch {
    // 저장소가 없거나(main 프로세스) 막혀 있으면 한국어다.
    return 'ko';
  }
}

let current: Lang = readStored();
if (host !== undefined) {
  host.document.documentElement.lang = current;
}

function apply(lang: Lang): void {
  if (lang === current) {
    return;
  }
  current = lang;
  if (host !== undefined) {
    host.document.documentElement.lang = lang;
  }
  for (const listener of listeners) {
    listener();
  }
}

export function isLang(value: unknown): value is Lang {
  return value === 'ko' || value === 'en';
}

export function getLang(): Lang {
  return current;
}

// 고른 언어를 이 PC 에 남기고 화면을 바로 그 말로 바꾼다.
export function setLang(lang: Lang): void {
  try {
    globalThis.localStorage.setItem(STORAGE_KEY, lang);
  } catch {
    // 남기지 못해도 지금 화면은 바꾼다. 다음에 켜면 한국어로 뜰 뿐이다.
  }
  apply(lang);
}

// 같은 PC 의 다른 창(상담 창)에서 언어를 바꾸면 이 창(울림 알림창)도 따라간다.
function onStorage(event: StorageEventLike): void {
  if (event.key === STORAGE_KEY) {
    apply(readStored());
  }
}

export function subscribeLang(listener: () => void): () => void {
  if (listeners.size === 0) {
    host?.addEventListener('storage', onStorage);
  }
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
    if (listeners.size === 0) {
      host?.removeEventListener('storage', onStorage);
    }
  };
}

const PLACEHOLDER = /\{(\d)(?::([^}]+))?\}/g;

/*
  한국어 문구가 곧 열쇠다: t('폴더 열기'). 영어를 고르면 영어 표에서 같은 열쇠를 찾고, 없으면 한국어를 그대로 보인다.
  {0} {1} 자리에 값을 넣는다. {0:으로} 처럼 조사를 적으면 한국어일 때 받침에 맞춰 붙인다(영어 문구는 {0} 만 쓴다).
*/
export function t(ko: string, ...values: readonly (string | number)[]): string {
  const template = current === 'en' ? (EN[ko] ?? ko) : ko;
  return template.replace(PLACEHOLDER, (_match, index: string, josa: string | undefined) => {
    const value = String(values[Number(index)] ?? '');
    return josa !== undefined && current === 'ko' ? withJosa(value, josa as Josa) : value;
  });
}

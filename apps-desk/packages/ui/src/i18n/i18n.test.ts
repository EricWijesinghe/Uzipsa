import { act, render, screen } from '@testing-library/react';
import { createElement } from 'react';
import { afterEach, describe, expect, it } from 'vitest';

import { LangRoot } from './LangRoot';
import { EN } from './en';
import { getLang, setLang, t } from './i18n';

function Title(): string {
  return t('설정');
}

describe('화면 언어', () => {
  afterEach(() => {
    act(() => {
      setLang('ko');
    });
    window.localStorage.clear();
  });

  it('처음에는 한국어다', () => {
    expect(getLang()).toBe('ko');
    expect(t('설정')).toBe('설정');
  });

  it('영어를 고르면 영어 표의 문구를 쓰고, 고른 것을 남긴다', () => {
    setLang('en');

    expect(t('설정')).toBe('Settings');
    expect(window.localStorage.getItem('desk.language')).toBe('en');
    expect(document.documentElement.lang).toBe('en');
  });

  it('값을 자리에 넣고, 한국어일 때만 받침에 맞는 조사를 붙인다', () => {
    expect(t('브랜드를 {0:으로} 정했어요', '서울')).toBe('브랜드를 서울로 정했어요');
    expect(t('브랜드를 {0:으로} 정했어요', '우집사')).toBe('브랜드를 우집사로 정했어요');
    expect(t('받은 사람을 {0:으로} 고쳤어요', '이상담')).toBe('받은 사람을 이상담으로 고쳤어요');

    setLang('en');

    expect(t('브랜드를 {0:으로} 정했어요', '서울')).toBe('Brand set to 서울');
    expect(t('{0} · 새 버전 {1} {2}', '1.0', '1.1', t('준비됨'))).toBe(
      '1.0 · new version 1.1 ready',
    );
  });

  it('영어 표에 없는 문구는 한국어 그대로 보인다', () => {
    setLang('en');

    expect(t('표에 없는 문구 {0}', 3)).toBe('표에 없는 문구 3');
  });

  it('언어를 바꾸면 화면을 새 말로 다시 그린다', () => {
    render(createElement(LangRoot, null, createElement('h1', null, createElement(Title))));

    expect(screen.getByRole('heading')).toHaveTextContent('설정');

    act(() => {
      setLang('en');
    });

    expect(screen.getByRole('heading')).toHaveTextContent('Settings');
  });

  it('다른 창에서 언어를 바꾸면 따라간다', () => {
    render(createElement(LangRoot, null, createElement('h1', null, createElement(Title))));

    window.localStorage.setItem('desk.language', 'en');
    act(() => {
      window.dispatchEvent(new StorageEvent('storage', { key: 'desk.language' }));
    });

    expect(screen.getByRole('heading')).toHaveTextContent('Settings');
  });

  it('표의 모든 문구가 두 말 모두에서 자리를 다 채우고, 덜 바뀐 표시가 남지 않는다', () => {
    const values = ['서울', 3, '1.1', '오후 2:00', 5, 6, 7, 8, 9, 10];
    const bad = (['ko', 'en'] as const).flatMap((lang) => {
      setLang(lang);
      return Object.keys(EN)
        .map((key) => [lang, key, t(key, ...values)] as const)
        .filter(([, , out]) => /[{}]/.test(out));
    });

    expect(bad).toStrictEqual([]);
  });
});

import { describe, expect, it } from 'vitest';

import { isAppNavigation } from './navigation';

describe('창이 옮겨 가도 되는 주소', () => {
  it('개발 서버 안에서의 이동은 허락한다', () => {
    const appUrl = 'http://localhost:5173/';

    expect(isAppNavigation('http://localhost:5173/', appUrl)).toBe(true);
    expect(isAppNavigation('http://localhost:5173/#/history', appUrl)).toBe(true);
  });

  it('개발 서버와 포트 · 호스트 · 프로토콜이 다르면 막는다', () => {
    const appUrl = 'http://localhost:5173/';

    expect(isAppNavigation('http://localhost:5174/', appUrl)).toBe(false);
    expect(isAppNavigation('http://example.test:5173/', appUrl)).toBe(false);
    expect(isAppNavigation('https://localhost:5173/', appUrl)).toBe(false);
  });

  it('설치본에서는 앱 전용 주소 안에서만 옮겨 간다', () => {
    const appUrl = 'app://desk/index.html';

    expect(isAppNavigation('app://desk/index.html#/search?q=1234', appUrl)).toBe(true);
    expect(isAppNavigation('app://other/index.html', appUrl)).toBe(false);
    expect(isAppNavigation('https://desk/index.html', appUrl)).toBe(false);
    expect(isAppNavigation('file:///C:/Windows/system.ini', appUrl)).toBe(false);
  });

  it('파일로 띄웠을 때는 같은 파일만 허락한다', () => {
    const appUrl = 'file:///C:/app/out/renderer/index.html';

    expect(isAppNavigation('file:///C:/app/out/renderer/index.html#/history', appUrl)).toBe(true);
    expect(isAppNavigation('file:///C:/Windows/system.ini', appUrl)).toBe(false);
  });

  it('주소가 아닌 글자는 막는다', () => {
    expect(isAppNavigation('not a url', 'http://localhost:5173/')).toBe(false);
    expect(isAppNavigation('http://localhost:5173/', 'not a url')).toBe(false);
  });
});

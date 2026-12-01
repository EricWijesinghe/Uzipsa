import { join, resolve } from 'node:path';

import { describe, expect, it } from 'vitest';

import { APP_URL, resolveAppFile } from './app-protocol';

const ROOT = resolve('/opt/desk/out/renderer');

describe('앱 전용 주소를 화면 파일로 바꾸기', () => {
  it('화면 폴더 안의 파일 경로를 돌려준다', () => {
    expect(resolveAppFile(APP_URL, ROOT)).toBe(join(ROOT, 'index.html'));
    expect(resolveAppFile('app://desk/assets/index-abc.js', ROOT)).toBe(
      join(ROOT, 'assets', 'index-abc.js'),
    );
  });

  it('주소 끝의 # · ? 는 파일을 고르는 데 쓰지 않는다', () => {
    expect(resolveAppFile('app://desk/index.html?v=1#/search?q=1234', ROOT)).toBe(
      join(ROOT, 'index.html'),
    );
  });

  it('경로가 비어 있으면 첫 화면이다', () => {
    expect(resolveAppFile('app://desk/', ROOT)).toBe(join(ROOT, 'index.html'));
    expect(resolveAppFile('app://desk', ROOT)).toBe(join(ROOT, 'index.html'));
  });

  it('한글 등 주소에 맞게 바뀐 글자는 되돌려 읽는다', () => {
    expect(resolveAppFile('app://desk/assets/%EA%B0%80.woff2', ROOT)).toBe(
      join(ROOT, 'assets', '가.woff2'),
    );
  });

  it.each([
    'app://desk/../../etc/passwd',
    'app://desk/%2e%2e/%2e%2e/etc/passwd',
    'app://desk/assets/..%2f..%2f..%2fsecret.txt',
    'app://desk/%2e%2e%5c%2e%2e%5csecret.txt',
    'app://desk/assets/%00.js',
    'app://desk/%E0%A4%A',
  ])('화면 폴더 밖을 가리키거나 깨진 주소는 받지 않는다: %s', (url) => {
    const file = resolveAppFile(url, ROOT);

    expect(file === null || file.startsWith(join(ROOT, '/'))).toBe(true);
  });

  it('우리 주소가 아니면 받지 않는다', () => {
    expect(resolveAppFile('app://other/index.html', ROOT)).toBeNull();
    expect(resolveAppFile('file:///opt/desk/out/renderer/index.html', ROOT)).toBeNull();
    expect(resolveAppFile('https://desk/index.html', ROOT)).toBeNull();
    expect(resolveAppFile('not a url', ROOT)).toBeNull();
  });
});

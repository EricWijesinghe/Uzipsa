import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

import { describe, expect, it } from 'vitest';

import { TITLE_BAR_COLORS, TITLE_BAR_HEIGHT } from './title-bar';

const tokens = readFileSync(
  fileURLToPath(new URL('../../../../packages/ui/src/styles/tokens.css', import.meta.url)),
  'utf8',
);

// 토큰 파일에는 밝은 테마 값만 있다.
function tokenValues(name: string): string[] {
  return [...tokens.matchAll(new RegExp(`^\\s*--${name}:\\s*([^;]+);`, 'gm'))].map(
    (match) => match[1] ?? '',
  );
}

describe('Windows 가 그리는 창 단추의 색 · 높이', () => {
  it('단추 뒤 바탕은 화면의 바탕색(--base)과 같다', () => {
    const values = tokenValues('base');

    expect(values).toHaveLength(1);
    expect(TITLE_BAR_COLORS.light.color).toBe(values[0]);
  });

  it('단추 그림은 화면의 글자색(--text = --grey-900)과 같다', () => {
    const [light] = tokenValues('grey-900');

    expect(tokenValues('text')[0]).toBe('var(--grey-900)');
    expect(TITLE_BAR_COLORS.light.symbolColor).toBe(light);
  });

  it('높이는 화면의 제목 표시줄 높이와 같다', () => {
    expect(tokenValues('titlebar-h')[0]).toBe(`${TITLE_BAR_HEIGHT}px`);
  });
});

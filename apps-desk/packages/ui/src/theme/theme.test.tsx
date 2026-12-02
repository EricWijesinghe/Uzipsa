import { render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';

import { ThemeProvider } from './ThemeProvider';
import { applyStoredTheme, readThemePreference } from './theme';
import { useTheme } from './theme-context';

import type { ReactElement } from 'react';

function Probe(): ReactElement {
  const { preference } = useTheme();
  return <p>{preference}</p>;
}

describe('테마', () => {
  afterEach(() => {
    window.localStorage.clear();
    document.documentElement.removeAttribute('data-theme');
  });

  it('늘 밝은 테마다 — 예전에 어둡게를 저장해 둔 PC 도', () => {
    window.localStorage.setItem('counselor.theme', 'dark');

    applyStoredTheme();

    expect(readThemePreference()).toBe('light');
    expect(document.documentElement).toHaveAttribute('data-theme', 'light');
  });

  it('UiProvider 안에서는 밝은 테마를 알린다', () => {
    render(
      <ThemeProvider>
        <Probe />
      </ThemeProvider>,
    );

    expect(screen.getByText('light')).toBeInTheDocument();
  });

  it('UiProvider 밖에서 쓰면 바로 알린다', () => {
    expect(() => render(<Probe />)).toThrow('useTheme 은 UiProvider 안에서만 쓸 수 있다');
  });
});

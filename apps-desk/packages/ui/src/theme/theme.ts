// 화면은 밝은 테마 하나뿐이다(사장님 결정 2026-11-30: 흰 화면만, 어두운 팔레트도 전환도 없다).
export type ThemePreference = 'light';

export function readThemePreference(): ThemePreference {
  return 'light';
}

export function applyThemePreference(): void {
  document.documentElement.setAttribute('data-theme', 'light');
}

// 화면을 그리기 전에 부른다.
export function applyStoredTheme(): void {
  applyThemePreference();
}

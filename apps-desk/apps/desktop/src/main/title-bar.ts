import type { WindowTheme } from '../shared/bridge';

// 화면의 제목 표시줄 높이(--titlebar-h)와 같아야 한다. Windows 가 그리는 단추가 이 높이를 채운다.
export const TITLE_BAR_HEIGHT = 40;

export interface TitleBarColors {
  // 단추 뒤 바탕. 화면의 바탕색(--base)과 같아야 단추 자리가 따로 떠 보이지 않는다.
  readonly color: string;
  // 최소화 · 최대화 · 닫기 그림의 색. 화면의 글자색(--text)과 같다.
  readonly symbolColor: string;
}

// 화면의 색 토큰을 옮겨 적은 것이다. 토큰이 바뀌면 테스트가 알려 준다.
export const TITLE_BAR_COLORS: Readonly<Record<WindowTheme, TitleBarColors>> = {
  light: { color: '#ebeef2', symbolColor: '#1a1f27' },
};

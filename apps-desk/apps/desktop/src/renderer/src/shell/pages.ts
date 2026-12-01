import type { IconName } from '@desk/ui';

export interface ShellPage {
  readonly path: string;
  readonly label: string;
  readonly icon: IconName;
  // Ctrl 과 함께 눌러 이 화면으로 가는 숫자.
  readonly digit: string;
}

export const DESK_PATH = '/';

// 메뉴는 이 셋과 설정뿐이다. 관리 기능은 관리자 웹에만 있다.
export const SHELL_PAGES: readonly ShellPage[] = [
  { path: DESK_PATH, label: '상담', icon: 'headset', digit: '1' },
  { path: '/history', label: '수신 기록', icon: 'history', digit: '2' },
  { path: '/search', label: '검색', icon: 'search', digit: '3' },
];

export const SETTINGS_PATH = '/settings';
export const SEARCH_PATH = '/search';

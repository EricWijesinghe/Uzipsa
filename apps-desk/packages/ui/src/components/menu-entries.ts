import type { IconName } from '../icons/shapes';

export interface MenuActionEntry {
  readonly kind: 'item';
  readonly label: string;
  readonly icon?: IconName;
  // 오른쪽에 흐리게 보이는 단축키 · 상태(예: 'Ctrl+W').
  readonly hint?: string;
  // 되돌릴 수 없는 일(삭제 등). 빨갛게 보인다.
  readonly danger?: boolean;
  readonly disabled?: boolean;
  readonly onSelect: () => void;
}

export interface MenuChoiceOption {
  readonly value: string;
  readonly label: string;
  readonly hint?: string;
}

// 여럿 중 하나를 고르는 묶음. 고른 것 앞에 표시가 붙는다.
export interface MenuChoiceEntry {
  readonly kind: 'choice';
  // 무엇을 고르는 묶음인지(화면 낭독기용).
  readonly label: string;
  readonly value: string;
  readonly options: readonly MenuChoiceOption[];
  // 곁글이 단축키가 아니라 그 줄의 설명이다(050 번호 옆의 브랜드 · 지역). 이름 옆에 붙여 적는다.
  readonly about?: boolean;
  readonly onChange: (value: string) => void;
}

export type MenuEntry = MenuActionEntry | MenuChoiceEntry;

// 메뉴는 구획의 목록이다. 구획 사이에 구분선이 들어간다.
export type MenuSections = readonly (readonly MenuEntry[])[];

// 고르면 메뉴가 그 자리에서 이 목록으로 바뀐다(브랜드 정하기 → 브랜드 목록).
// 버튼에서 펼치는 메뉴에만 넣을 수 있다.
export interface MenuStepEntry {
  readonly kind: 'step';
  readonly label: string;
  readonly icon?: IconName;
  readonly disabled?: boolean;
  readonly sections: MenuSections;
}

export type MenuRootSections = readonly (readonly (MenuEntry | MenuStepEntry)[])[];

export function sectionKey(section: readonly (MenuEntry | MenuStepEntry)[]): string {
  return section.map((entry) => entry.label).join('|');
}

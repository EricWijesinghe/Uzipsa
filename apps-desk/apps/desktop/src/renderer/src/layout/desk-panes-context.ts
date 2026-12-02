import { createContext, use } from 'react';

export type SidePane = 'today' | 'quote';

export interface DeskPanesState {
  // 창이 좁아 접힌 칸. 접힌 칸은 단추로 열어 통화 칸 위에 띄운다.
  readonly collapsed: Readonly<Record<SidePane, boolean>>;
  // 지금 떠 있는 칸.
  readonly open: SidePane | null;
  readonly toggle: (pane: SidePane) => void;
  readonly close: () => void;
}

export const DeskPanesContext = createContext<DeskPanesState | null>(null);

export function useDeskPanes(): DeskPanesState {
  const state = use(DeskPanesContext);
  if (state === null) {
    throw new Error('useDeskPanes 는 DeskPanes 안에서만 쓸 수 있다');
  }
  return state;
}

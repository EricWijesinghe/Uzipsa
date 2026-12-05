import { t } from '@desk/ui';
import { useEffect, useRef } from 'react';

import { useBreakpoint } from '../shell/breakpoint';

import { Splitter } from './Splitter';
import { useStoredWidth } from './use-stored-width';

import type { WidthRange } from './use-stored-width';
import type { CSSProperties, PointerEvent, ReactElement, ReactNode } from 'react';

export interface SplitPaneProps {
  // 화면마다 너비를 따로 기억한다.
  readonly storageKey: string;
  readonly listLabel: string;
  readonly list: ReactNode;
  // null 이면 상세 칸이 닫혀 있다. 줄을 골랐을 때만 연다.
  readonly detail: ReactNode;
  readonly onCloseDetail: () => void;
}

const DETAIL_RANGE: WidthRange = { min: 340, max: 640, initial: 420 };

// 떠 있는 상세 칸을 닫지 않을 자리(예: 다른 줄을 고르는 목록의 줄). 이 표시가 있는 곳을 눌러도 닫히지 않는다.
export const KEEP_DETAIL_ATTRIBUTE = 'data-keep-detail';

// 목록 | 상세 두 칸. 창이 좁으면 상세 칸이 목록 위에 떠서 열리고, 바깥을 누르거나 Esc 를 누르면 닫힌다.
export function SplitPane({
  storageKey,
  listLabel,
  list,
  detail,
  onCloseDetail,
}: SplitPaneProps): ReactElement {
  const breakpoint = useBreakpoint();
  const detailWidth = useStoredWidth(`counselor.split.${storageKey}`, DETAIL_RANGE);
  const detailRef = useRef<HTMLElement>(null);
  const isOpen = detail !== null && detail !== undefined && detail !== false;
  const floating = breakpoint === 'narrow' || breakpoint === 'compact';

  useEffect(() => {
    if (!isOpen) {
      return undefined;
    }
    const onKeyDown = (event: KeyboardEvent): void => {
      // 열려 있는 메뉴가 Esc 를 먼저 쓴다. 메뉴를 닫는 Esc 로 상세 칸까지 닫히면 안 된다.
      if (event.key === 'Escape' && document.querySelector('[role="menu"]') === null) {
        onCloseDetail();
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [isOpen, onCloseDetail]);

  const onPointerDown = (event: PointerEvent<HTMLDivElement>): void => {
    if (!isOpen || !floating || !(event.target instanceof Element)) {
      return;
    }
    // 상세 칸이 띄운 메뉴 · 대화상자는 화면 맨 바깥에 그려지는데, 거기서 누른 것도 React 를 타고 여기까지 올라온다.
    // 바깥을 누른 것으로 치면 메뉴의 항목이 눌리기 전에 상세 칸이 닫혀 버린다. 이 칸 안에서 누른 것만 본다.
    if (!event.currentTarget.contains(event.target)) {
      return;
    }
    const keep = event.target.closest(`[${KEEP_DETAIL_ATTRIBUTE}]`) !== null;
    if (!keep && detailRef.current?.contains(event.target) !== true) {
      onCloseDetail();
    }
  };

  const style: CSSProperties & Record<'--detail-w', string> = {
    '--detail-w': `${detailWidth.width}px`,
  };

  return (
    <div
      className="split"
      data-detail={isOpen ? 'open' : undefined}
      style={style}
      onPointerDown={onPointerDown}
    >
      <section className="pane pane--list" aria-label={listLabel}>
        {list}
      </section>
      <Splitter
        name="detail"
        label={t('상세 너비')}
        stored={detailWidth}
        range={DETAIL_RANGE}
        direction={-1}
      />
      <section ref={detailRef} className="pane pane--detail" aria-label={t('상세')}>
        {detail}
      </section>
    </div>
  );
}

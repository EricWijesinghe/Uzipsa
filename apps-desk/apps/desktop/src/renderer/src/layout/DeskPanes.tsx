import { t } from '@desk/ui';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';

import { useBreakpoint } from '../shell/breakpoint';

import { Splitter } from './Splitter';
import { DeskPanesContext } from './desk-panes-context';
import { useStoredWidth } from './use-stored-width';

import type { DeskPanesState, SidePane } from './desk-panes-context';
import type { WidthRange } from './use-stored-width';
import type { CSSProperties, PointerEvent, ReactElement, ReactNode } from 'react';

export interface DeskPanesProps {
  readonly today: ReactNode;
  readonly call: ReactNode;
  readonly quote: ReactNode;
}

const TODAY_RANGE: WidthRange = { min: 240, max: 420, initial: 296 };
const QUOTE_RANGE: WidthRange = { min: 300, max: 440, initial: 336 };

// 접힌 칸을 여닫는 단추. 이 단추를 누른 것은 "바깥을 눌러 닫기"로 치지 않는다.
export const PANE_TOGGLE_ATTRIBUTE = 'data-pane-toggle';

// 상담 화면의 세 칸: 오늘 들어온 전화 | 통화 | 견적.
// 창이 좁아지면 옆 칸부터 접힌다 — wide: 세 칸, mid: 목록 접힘, narrow · compact: 목록 · 견적 접힘.
export function DeskPanes({ today, call, quote }: DeskPanesProps): ReactElement {
  const breakpoint = useBreakpoint();
  const todayWidth = useStoredWidth('counselor.desk.today-width', TODAY_RANGE);
  const quoteWidth = useStoredWidth('counselor.desk.quote-width', QUOTE_RANGE);
  const todayRef = useRef<HTMLElement>(null);
  const quoteRef = useRef<HTMLElement>(null);

  const todayCollapsed = breakpoint !== 'wide';
  const quoteCollapsed = breakpoint === 'narrow' || breakpoint === 'compact';
  const [open, setOpen] = useState<SidePane | null>(null);
  // 창 폭의 단계가 바뀌면 떠 있던 칸을 닫는다. 그리는 도중에 바로잡아서, 한 번이라도 잘못된 모양이 보이지 않게 한다.
  const [seenBreakpoint, setSeenBreakpoint] = useState(breakpoint);
  if (seenBreakpoint !== breakpoint) {
    setSeenBreakpoint(breakpoint);
    setOpen(null);
  }

  const close = useCallback(() => {
    setOpen(null);
  }, []);
  const toggle = useCallback((pane: SidePane) => {
    setOpen((current) => (current === pane ? null : pane));
  }, []);

  useEffect(() => {
    if (open === null) {
      return undefined;
    }
    const onKeyDown = (event: KeyboardEvent): void => {
      if (event.key === 'Escape') {
        setOpen(null);
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);

  const onPointerDown = (event: PointerEvent<HTMLDivElement>): void => {
    if (open === null || !(event.target instanceof Element)) {
      return;
    }
    const pane = open === 'today' ? todayRef.current : quoteRef.current;
    const onToggle = event.target.closest(`[${PANE_TOGGLE_ATTRIBUTE}]`) !== null;
    if (!onToggle && pane?.contains(event.target) !== true) {
      close();
    }
  };

  const state = useMemo<DeskPanesState>(
    () => ({
      collapsed: { today: todayCollapsed, quote: quoteCollapsed },
      open,
      toggle,
      close,
    }),
    [todayCollapsed, quoteCollapsed, open, toggle, close],
  );

  const style: CSSProperties & Record<'--today-w' | '--quote-w', string> = {
    '--today-w': `${todayWidth.width}px`,
    '--quote-w': `${quoteWidth.width}px`,
  };

  return (
    <DeskPanesContext value={state}>
      <div className="desk" data-open={open ?? ''} style={style} onPointerDown={onPointerDown}>
        <section ref={todayRef} className="pane pane--today" aria-label={t('오늘 들어온 전화')}>
          {today}
        </section>
        <Splitter
          name="today"
          label={t('목록 너비')}
          stored={todayWidth}
          range={TODAY_RANGE}
          direction={1}
        />
        <section className="pane pane--call" aria-label={t('통화')}>
          {call}
        </section>
        <Splitter
          name="quote"
          label={t('견적 너비')}
          stored={quoteWidth}
          range={QUOTE_RANGE}
          direction={-1}
        />
        <section ref={quoteRef} className="pane pane--quote" aria-label={t('견적')}>
          {quote}
        </section>
      </div>
    </DeskPanesContext>
  );
}
